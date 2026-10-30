package db.migration;

import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

// DEV-675 — DEV-674 이전에 저장된 이름을 완성형(NFC)으로 바꾼다. 맥 파일명은 한글 자모가 쪼개진 NFD 로 올라와
// LIKE 검색에 걸리지 않고 앱 손글씨 글꼴(완성형만 있음)도 적용되지 않는다.
// MySQL 에는 유니코드 정규화 함수가 없어 PK 단위로 읽어 자바에서 판정하고, 값이 바뀌는 행만 PK 로 UPDATE 한다.
// 앱 계정 권한 안에서 돌아야 하므로 SELECT·UPDATE 만 쓴다(임시·백업 테이블 금지). 다시 돌려도 0건이라 멱등이다.
// S3 경로 칼럼(file.url, notion_image.object_key)은 객체 키와 어긋나므로 대상이 아니다.
public class V21__normalize_names_to_nfc extends BaseJavaMigration {

    private static final Logger log = LoggerFactory.getLogger(V21__normalize_names_to_nfc.class);

    private static final int PAGE_SIZE = 1000;

    // 앞 5개는 파일 이름에서 온 칸, 뒤 5개는 티켓의 점검 대상 칸(NFD 가 없으면 0건으로 끝난다)
    private static final List<Target> TARGETS = List.of(
            new Target("file", List.of("id"), "name"),
            new Target("quiz_folder", List.of("folder_id"), "name"),
            new Target("quiz", List.of("quiz_id"), "source_name"),
            new Target("quiz_generation_job", List.of("job_id"), "folder_name"),
            new Target("quiz_generation_job_file", List.of("job_id", "file_order"), "file_name"),
            new Target("exam", List.of("id"), "name"),
            new Target("notion_page", List.of("id"), "title"),
            new Target("notion_connection", List.of("id"), "workspace_name"),
            new Target("topic", List.of("topic_id"), "title"),
            new Target("concept", List.of("concept_id"), "name"));

    private record Target(String table, List<String> keys, String column) {

        String label() {
            return table + "." + column;
        }
    }

    @Override
    public void migrate(Context context) throws SQLException {
        normalizeAll(context.getConnection(), PAGE_SIZE);
    }

    // 칸별 변환 건수(테이블.칼럼 → 건수). 테스트가 Flyway 밖에서 다시 불러 재실행 0건과 페이지 경계를 검증한다.
    public static Map<String, Integer> normalizeAll(Connection connection, int pageSize) throws SQLException {
        Map<String, Integer> converted = new LinkedHashMap<>();
        for (Target target : TARGETS) {
            int count = normalize(connection, target, pageSize);
            converted.put(target.label(), count);
            log.info("NFC 백필 {}: {}건", target.label(), count);
        }
        return converted;
    }

    private static int normalize(Connection connection, Target target, int pageSize) throws SQLException {
        String keyColumns = String.join(", ", target.keys());
        String keyParams = target.keys().stream().map(k -> "?").collect(Collectors.joining(", "));
        String firstPage = "SELECT " + keyColumns + ", " + target.column() + " FROM " + target.table()
                + " ORDER BY " + keyColumns + " LIMIT " + pageSize;
        String nextPage = "SELECT " + keyColumns + ", " + target.column() + " FROM " + target.table()
                + " WHERE (" + keyColumns + ") > (" + keyParams + ") ORDER BY " + keyColumns + " LIMIT " + pageSize;
        String update = "UPDATE " + target.table() + " SET " + target.column() + " = ? WHERE "
                + target.keys().stream().map(k -> k + " = ?").collect(Collectors.joining(" AND "));

        int converted = 0;
        List<Object> lastKey = null;
        while (true) {
            List<Row> page = readPage(connection, lastKey == null ? firstPage : nextPage, lastKey, target);
            if (page.isEmpty()) {
                return converted;
            }
            converted += updateChanged(connection, update, page, target);
            lastKey = page.getLast().key();
            if (page.size() < pageSize) {
                return converted;
            }
        }
    }

    private static List<Row> readPage(Connection connection, String sql, List<Object> afterKey, Target target)
            throws SQLException {
        try (PreparedStatement select = connection.prepareStatement(sql)) {
            if (afterKey != null) {
                for (int i = 0; i < afterKey.size(); i++) {
                    select.setObject(i + 1, afterKey.get(i));
                }
            }
            List<Row> rows = new ArrayList<>();
            try (ResultSet rs = select.executeQuery()) {
                while (rs.next()) {
                    List<Object> key = new ArrayList<>(target.keys().size());
                    for (int i = 1; i <= target.keys().size(); i++) {
                        key.add(rs.getObject(i));
                    }
                    rows.add(new Row(key, rs.getString(target.keys().size() + 1)));
                }
            }
            return rows;
        }
    }

    private static int updateChanged(Connection connection, String sql, List<Row> page, Target target)
            throws SQLException {
        int changed = 0;
        try (PreparedStatement update = connection.prepareStatement(sql)) {
            for (Row row : page) {
                if (row.value() == null) {
                    continue;
                }
                String nfc = Normalizer.normalize(row.value(), Normalizer.Form.NFC);
                if (nfc.equals(row.value())) {
                    continue;
                }
                // 한글은 NFC 가 항상 짧다. 합성 제외 문자처럼 길어지는 드문 경우는 칼럼 길이 초과로 배포가 막히지 않게 둔다
                if (nfc.codePointCount(0, nfc.length()) > row.value().codePointCount(0, row.value().length())) {
                    log.warn("NFC 백필 건너뜀 — 정규화 뒤 길어짐 {} key={}", target.label(), row.key());
                    continue;
                }
                update.setString(1, nfc);
                for (int i = 0; i < row.key().size(); i++) {
                    update.setObject(i + 2, row.key().get(i));
                }
                update.addBatch();
                changed++;
            }
            if (changed > 0) {
                update.executeBatch();
            }
        }
        return changed;
    }

    private record Row(List<Object> key, String value) {
    }
}
