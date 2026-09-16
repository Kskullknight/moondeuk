package kr.moondeuk.api.shared.infrastructure;

import kr.moondeuk.api.support.AbstractIntegrationTest;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationVersion;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 운영 앱 계정과 같은 권한으로 Flyway 마이그레이션을 검증한다.
 *
 * <p>Testcontainers 가 만드는 기본 계정은 {@code GRANT ALL} 이라 {@code CREATE TEMPORARY TABLES} 같은
 * 별도 권한이 필요한 구문을 잡아내지 못한다(2026-09-10 dev V5 기동 실패, MySQL 1044).
 * 여기서는 운영 앱 계정 수준의 권한만 가진 계정으로 전체 마이그레이션을 실행해
 * 같은 사고가 CI 에서 먼저 드러나게 한다.
 */
class FlywayRestrictedUserMigrationTest extends AbstractIntegrationTest {

    private static final String DATABASE = "moondeuk_restricted";
    private static final String USER = "restricted_app";
    private static final String PASSWORD = "restricted";
    /** 운영 앱 계정 권한 — CREATE TEMPORARY TABLES 는 의도적으로 제외한다. */
    private static final String GRANTS =
            "SELECT, INSERT, UPDATE, DELETE, CREATE, DROP, ALTER, INDEX, REFERENCES, LOCK TABLES";

    private static final String SEED_EXAM_NAME = "문득 사용법 모의고사";

    @BeforeAll
    static void createRestrictedUser() throws SQLException {
        try (Connection root = rootConnection(); Statement st = root.createStatement()) {
            st.execute("DROP USER IF EXISTS '" + USER + "'@'%'");
            st.execute("CREATE USER '" + USER + "'@'%' IDENTIFIED BY '" + PASSWORD + "'");
            st.execute("GRANT " + GRANTS + " ON `" + DATABASE + "`.* TO '" + USER + "'@'%'");
        }
    }

    @BeforeEach
    void recreateDatabase() throws SQLException {
        try (Connection root = rootConnection(); Statement st = root.createStatement()) {
            st.execute("DROP DATABASE IF EXISTS `" + DATABASE + "`");
            st.execute("CREATE DATABASE `" + DATABASE + "`");
        }
    }

    @Nested
    class 제한된_권한_계정 {

        @Test
        void 임시_테이블_권한_없이_전체_마이그레이션이_성공한다() {
            // given
            Flyway flyway = restrictedFlyway(null);
            MigrationVersion latest = MigrationVersion.fromVersion(
                    flyway.info().pending()[flyway.info().pending().length - 1].getVersion().getVersion());

            // when
            flyway.migrate();

            // then
            assertThat(flyway.info().current().getVersion()).isEqualTo(latest);
            assertThat(flyway.info().pending()).isEmpty();
        }
    }

    @Nested
    class V5_예시_시드_삭제 {

        @BeforeEach
        void migrateToV4AndSeed() throws SQLException {
            restrictedFlyway("4").migrate();
            try (Connection c = restrictedConnection(); Statement st = c.createStatement()) {
                // 예시 폴더(is_example=1)와 그 퀴즈
                st.execute(insertFolder("folder-example", 1));
                st.execute(insertQuiz("quiz-example", "folder-example"));
                st.execute("INSERT INTO quiz_choices (quiz_id, choice_order, choice) VALUES ('quiz-example', 0, 'c')");
                st.execute("INSERT INTO review_card (quiz_id, state, due_at) VALUES ('quiz-example', 'NEW', NOW())");
                st.execute("INSERT INTO review_log (id, quiz_id, grade, overdue_days, reviewed_at) VALUES ('log-1', 'quiz-example', 'GOOD', 0, NOW())");
                st.execute("INSERT INTO quiz_folder_source (folder_id, file_id, source_type) VALUES ('folder-example', 'file-1', 'FILE')");
                // 사용자 폴더와 퀴즈
                st.execute(insertFolder("folder-user", 0));
                st.execute(insertQuiz("quiz-user", "folder-user"));

                // 1) 예시 퀴즈를 스냅샷한 시드 시험
                st.execute(insertExam("exam-seed", SEED_EXAM_NAME));
                st.execute(insertExamQuestion(1, "exam-seed", "quiz-example"));
                st.execute("INSERT INTO exam_question_choices (exam_question_id, choice_order, choice) VALUES (1, 0, 'c')");
                // 2) 퀴즈가 하드 삭제돼 문항이 없는 고아 시드 시험
                st.execute(insertExam("exam-orphan", SEED_EXAM_NAME));
                // 3) 이름은 같지만 사용자 퀴즈를 참조하는 시험 — 남아야 한다
                st.execute(insertExam("exam-user", SEED_EXAM_NAME));
                st.execute(insertExamQuestion(2, "exam-user", "quiz-user"));
                st.execute("INSERT INTO exam_question_choices (exam_question_id, choice_order, choice) VALUES (2, 0, 'c')");
            }
        }

        @Test
        void 시드_시험과_예시_폴더_데이터만_지우고_사용자_시험은_남긴다() throws SQLException {
            // when
            restrictedFlyway(null).migrate();

            // then
            try (Connection c = restrictedConnection()) {
                assertThat(ids(c, "SELECT id FROM exam ORDER BY id")).containsExactly("exam-user");
                assertThat(count(c, "SELECT COUNT(*) FROM exam_question")).isEqualTo(1);
                assertThat(count(c, "SELECT COUNT(*) FROM exam_question WHERE exam_id = 'exam-user'")).isEqualTo(1);
                assertThat(count(c, "SELECT COUNT(*) FROM exam_question_choices")).isEqualTo(1);
                assertThat(ids(c, "SELECT quiz_id FROM quiz")).containsExactly("quiz-user");
                assertThat(ids(c, "SELECT folder_id FROM quiz_folder")).containsExactly("folder-user");
                assertThat(count(c, "SELECT COUNT(*) FROM quiz_choices")).isZero();
                assertThat(count(c, "SELECT COUNT(*) FROM review_card")).isZero();
                assertThat(count(c, "SELECT COUNT(*) FROM review_log")).isZero();
                assertThat(count(c, "SELECT COUNT(*) FROM quiz_folder_source")).isZero();
            }
        }

        @Test
        void 작업용_테이블을_남기지_않는다() throws SQLException {
            // when
            restrictedFlyway(null).migrate();

            // then
            try (Connection c = restrictedConnection()) {
                assertThat(ids(c, "SELECT table_name FROM information_schema.tables"
                        + " WHERE table_schema = '" + DATABASE + "' AND table_name LIKE '%example_exam%'")).isEmpty();
            }
        }
    }

    private static Flyway restrictedFlyway(String target) {
        var config = Flyway.configure()
                .dataSource(jdbcUrl(DATABASE), USER, PASSWORD)
                .locations("classpath:db/migration");
        if (target != null) {
            config = config.target(target);
        }
        return config.load();
    }

    private static Connection rootConnection() throws SQLException {
        return DriverManager.getConnection(jdbcUrl(""), "root", MYSQL.getPassword());
    }

    private static Connection restrictedConnection() throws SQLException {
        return DriverManager.getConnection(jdbcUrl(DATABASE), USER, PASSWORD);
    }

    private static String jdbcUrl(String database) {
        return "jdbc:mysql://" + MYSQL.getHost() + ":" + MYSQL.getMappedPort(3306) + "/" + database;
    }

    private static String insertFolder(String id, int example) {
        return "INSERT INTO quiz_folder (folder_id, member_id, name, active, created_at, updated_at, is_deleted, is_example)"
                + " VALUES ('" + id + "', 'member-1', 'f', 1, NOW(), NOW(), 0, " + example + ")";
    }

    private static String insertQuiz(String id, String folderId) {
        return "INSERT INTO quiz (quiz_id, folder_id, question, active, created_at, updated_at, is_deleted, answer_number)"
                + " VALUES ('" + id + "', '" + folderId + "', 'q', 1, NOW(), NOW(), 0, 1)";
    }

    private static String insertExam(String id, String name) {
        return "INSERT INTO exam (id, owner_id, name, status, folder_count, created_at, last_activity_at)"
                + " VALUES ('" + id + "', 'member-1', '" + name + "', 'READY', 1, NOW(), NOW())";
    }

    private static String insertExamQuestion(long id, String examId, String quizId) {
        return "INSERT INTO exam_question (id, exam_id, quiz_id, question_order, question, source_ref, answer_number)"
                + " VALUES (" + id + ", '" + examId + "', '" + quizId + "', 0, 'q', 'src', 1)";
    }

    private static java.util.List<String> ids(Connection c, String sql) throws SQLException {
        var list = new java.util.ArrayList<String>();
        try (Statement st = c.createStatement(); ResultSet rs = st.executeQuery(sql)) {
            while (rs.next()) {
                list.add(rs.getString(1));
            }
        }
        return list;
    }

    private static long count(Connection c, String sql) throws SQLException {
        try (Statement st = c.createStatement(); ResultSet rs = st.executeQuery(sql)) {
            rs.next();
            return rs.getLong(1);
        }
    }
}
