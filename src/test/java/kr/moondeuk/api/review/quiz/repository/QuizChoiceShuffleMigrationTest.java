package kr.moondeuk.api.review.quiz.repository;

import kr.moondeuk.api.support.AbstractApiIntegrationTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;

import java.nio.charset.StandardCharsets;
import java.sql.Statement;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * V22__quiz_choice_shuffle.sql 데이터 정정 검증 (DEV-420).
 *
 * <p>컨텍스트 부팅 시 Flyway 가 V22 를 이미 실행했으므로(문법 검증은 그걸로 충분),
 * 여기서는 소급 대상 모양(정답-첫번째)의 데이터를 직접 넣고 스크립트 문장을 다시 실행해
 * 데이터 정합성을 검증한다. 스크립트는 전체 행 대상이지만 단언은 이 테스트가 넣은 행으로만
 * 한다 — 공유 컨테이너의 다른 잔여 데이터는 재회전돼도 무해하다.
 *
 * <p>V22 는 앱 DB 유저 권한(bootstrap-app-user.sql — CREATE TEMPORARY TABLES 없음) 안에서
 * 순수 UPDATE 만 쓴다. 회전(CRC32 오프셋)이라 재실행마다 결과가 달라지지 않는 점도 검증에 유리.
 */
class QuizChoiceShuffleMigrationTest extends AbstractApiIntegrationTest {

    private static final List<String> FIXED_CHOICES =
            List.of("다음 복습이 더 멀어져요", "다음 복습이 더 가까워져요", "퀴즈가 삭제돼요", "복습 주기가 초기화돼요");

    @Autowired
    JdbcTemplate jdbc;

    @Test
    void 보기를_셔플해도_정답_텍스트가_보존되고_위치가_분산된다() {
        // given — 정답이 전부 첫 보기(소급 전 상태)인 퀴즈 30건
        String folderId = insertFolder("mig-user-1", false);
        List<String> quizIds = new ArrayList<>();
        for (int i = 0; i < 30; i++) {
            quizIds.add(insertQuiz(folderId, "질문 " + i,
                    List.of("정답" + i, "오답" + i + "-1", "오답" + i + "-2", "오답" + i + "-3"), 0));
        }

        // when
        runMigrationScript();

        // then — 보기는 순열 그대로, answer_number 는 여전히 정답 텍스트를 가리키고, 위치가 분산된다
        Set<Integer> positions = new HashSet<>();
        for (int i = 0; i < quizIds.size(); i++) {
            List<String> choices = jdbc.queryForList(
                    "SELECT choice FROM quiz_choices WHERE quiz_id = ? ORDER BY choice_order",
                    String.class, quizIds.get(i));
            Integer answerNumber = jdbc.queryForObject(
                    "SELECT answer_number FROM quiz WHERE quiz_id = ?", Integer.class, quizIds.get(i));
            assertThat(choices).containsExactlyInAnyOrder(
                    "정답" + i, "오답" + i + "-1", "오답" + i + "-2", "오답" + i + "-3");
            assertThat(choices.get(answerNumber)).isEqualTo("정답" + i);
            positions.add(answerNumber);
        }
        // 30건 전부가 같은 위치로 셔플될 확률은 4×(1/4)^30 — 사실상 0
        assertThat(positions.size()).isGreaterThan(1);
    }

    @Test
    void 예시_폴더의_원문_그대로인_쉬웠어요_문항만_문구가_정정된다() {
        // given — 예시 폴더의 원문 문항 / 사용자가 고친 문항 / 일반 폴더의 동일 문구 문항
        String exampleFolder = insertFolder("mig-user-2", true);
        String normalFolder = insertFolder("mig-user-2", false);
        String target = insertQuiz(exampleFolder, "복습 채점에서 \"쉬웠어요\"를 고르면?", FIXED_CHOICES, 0);
        String edited = insertQuiz(exampleFolder, "사용자가 고친 질문", FIXED_CHOICES, 0);
        String notExample = insertQuiz(normalFolder, "복습 채점에서 \"쉬웠어요\"를 고르면?", FIXED_CHOICES, 0);

        // when
        runMigrationScript();

        // then
        assertThat(question(target)).isEqualTo("복습에서 \"기억났어요\"를 고르면?");
        assertThat(question(edited)).isEqualTo("사용자가 고친 질문");
        assertThat(question(notExample)).isEqualTo("복습 채점에서 \"쉬웠어요\"를 고르면?");
    }

    private String question(String quizId) {
        return jdbc.queryForObject("SELECT question FROM quiz WHERE quiz_id = ?", String.class, quizId);
    }

    private String insertFolder(String memberId, boolean example) {
        String folderId = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO quiz_folder (folder_id, member_id, name, active, is_deleted, "
                        + "is_example, created_at, updated_at) VALUES (?, ?, ?, TRUE, FALSE, ?, ?, ?)",
                folderId, memberId, "마이그레이션 검증 폴더", example, now(), now());
        return folderId;
    }

    private String insertQuiz(String folderId, String question, List<String> choices, int answerNumber) {
        String quizId = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO quiz (quiz_id, folder_id, question, answer_number, active, "
                        + "is_deleted, created_at, updated_at) VALUES (?, ?, ?, ?, TRUE, FALSE, ?, ?)",
                quizId, folderId, question, answerNumber, now(), now());
        for (int order = 0; order < choices.size(); order++) {
            jdbc.update("INSERT INTO quiz_choices (quiz_id, choice_order, choice) VALUES (?, ?, ?)",
                    quizId, order, choices.get(order));
        }
        return quizId;
    }

    private static Timestamp now() {
        return Timestamp.from(Instant.now());
    }

    /** V22 스크립트를 실제 파일에서 읽어 단일 커넥션으로 실행한다 — 테스트와 배포 SQL 의 이중화 방지. */
    private void runMigrationScript() {
        String script;
        try {
            script = new ClassPathResource("db/migration/V22__quiz_choice_shuffle.sql")
                    .getContentAsString(StandardCharsets.UTF_8);
        } catch (java.io.IOException e) {
            throw new IllegalStateException("V22 스크립트를 읽지 못했습니다", e);
        }
        jdbc.execute((java.sql.Connection con) -> {
            try (Statement statement = con.createStatement()) {
                for (String sql : script.split(";")) {
                    if (sql.replaceAll("--[^\n]*", "").isBlank()) {
                        continue;
                    }
                    statement.execute(sql);
                }
            }
            return null;
        });
    }
}
