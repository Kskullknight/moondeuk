package kr.moondeuk.api.shared.infrastructure;

import db.migration.V21__normalize_names_to_nfc;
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
import java.util.Map;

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

    // DEV-518 — V9(확장 단계): 버킷 컬럼 추가 + 월쿼터 잔여분을 구독 크레딧으로 전환. 아무것도 지우지 않는다.
    @Nested
    class V9_구독_크레딧_확장 {

        // 활성 구독의 만료 시각(초) — 기간 키는 앱이 만들던 그대로 epoch millis 문자열
        private static final long ACTIVE_EXPIRY = 2_082_758_400L; // 2036-01-01T00:00:00Z (TIMESTAMP 상한 2038 이내)
        private static final String ACTIVE_KEY = ACTIVE_EXPIRY * 1000 + "";

        @BeforeEach
        void migrateToV8AndSeed() throws SQLException {
            restrictedFlyway("8").migrate();
            try (Connection c = restrictedConnection(); Statement st = c.createStatement()) {
                // 구독자 A — 이번 주기 4개 사용(그중 2개는 미완료 QUOTA 잡의 예약분) → 예약 해제 후 잔여 8
                st.execute(insertSubscription("sub-a", "FROM_UNIXTIME(" + ACTIVE_EXPIRY + ")"));
                st.execute(insertUsage("sub-a", ACTIVE_KEY, 4));
                st.execute(insertUsage("sub-a", "1000", 9)); // 지난 주기 사용량 — 무시돼야 한다
                st.execute(insertJob("job-quota", "sub-a", "RUNNING", "'QUOTA'"));
                st.execute(insertJobFile("job-quota", 0));
                st.execute(insertJobFile("job-quota", 1));
                // 구독자 B — 이번 주기 미사용(사용량 행 없음) → 10
                st.execute(insertSubscription("sub-b", "FROM_UNIXTIME(" + ACTIVE_EXPIRY + ")"));
                // 구독자 C — 한도 소진 → 지급 없음
                st.execute(insertSubscription("sub-c", "FROM_UNIXTIME(" + ACTIVE_EXPIRY + ")"));
                st.execute(insertUsage("sub-c", ACTIVE_KEY, 10));
                // 만료된 구독자 — 지급 없음
                st.execute(insertSubscription("sub-expired", "DATE_SUB(NOW(), INTERVAL 1 DAY)"));
                // 무료 회원 — 잔액 3, 미완료 CREDIT 잡(2파일)과 이미 끝난 CREDIT 잡(1파일)
                st.execute("INSERT INTO member_credit (member_id, balance, updated_at) VALUES ('free-1', 3, NOW(6))");
                st.execute("INSERT INTO credit_transaction (member_id, amount, type, ref_id, created_at)"
                        + " VALUES ('free-1', 6, 'SIGNUP', 'free-1', NOW(6))");
                st.execute(insertJob("job-credit", "free-1", "PENDING", "'CREDIT'"));
                st.execute(insertJobFile("job-credit", 0));
                st.execute(insertJobFile("job-credit", 1));
                st.execute(insertJob("job-done", "free-1", "SUCCEEDED", "'CREDIT'"));
                st.execute(insertJobFile("job-done", 0));
            }
        }

        @Test
        void 기존_원장은_유효기간_없는_버킷이_되고_잔액_컬럼은_그대로_남는다() throws SQLException {
            restrictedFlyway("9").migrate();

            try (Connection c = restrictedConnection()) {
                assertThat(ids(c, "SELECT bucket FROM credit_transaction WHERE type = 'SIGNUP'"))
                        .containsExactly("PURCHASED");
                assertThat(ids(c, "SELECT column_name FROM information_schema.columns WHERE table_schema = '"
                        + DATABASE + "' AND table_name = 'member_credit' ORDER BY ordinal_position"))
                        .containsExactly("member_id", "subscription_balance", "balance", "updated_at");
                assertThat(ids(c, "SELECT index_name FROM information_schema.statistics WHERE table_schema = '"
                        + DATABASE + "' AND table_name = 'credit_transaction' AND non_unique = 0"
                        + " AND index_name LIKE 'uk_%' GROUP BY index_name"))
                        .containsExactly("uk_credit_transaction_type_ref_bucket");
            }
        }

        @Test
        void 활성_구독자는_잔여_한도만큼_구독_크레딧을_1회_지급받는다() throws SQLException {
            restrictedFlyway("9").migrate();

            try (Connection c = restrictedConnection()) {
                assertThat(count(c, subscriptionBalanceOf("sub-a"))).isEqualTo(8); // 10 - (4 - 예약 2)
                assertThat(count(c, subscriptionBalanceOf("sub-b"))).isEqualTo(10);
                assertThat(count(c, "SELECT COUNT(*) FROM member_credit WHERE member_id IN ('sub-c', 'sub-expired')"))
                        .isZero();
                assertThat(ids(c, "SELECT CONCAT(member_id, ':', amount, ':', ref_id) FROM credit_transaction"
                        + " WHERE type = 'SUBSCRIPTION_GRANT' AND bucket = 'SUBSCRIPTION' ORDER BY member_id"))
                        .containsExactly("sub-a:8:migration:v9:sub-a", "sub-b:10:migration:v9:sub-b");
            }
        }

        @Test
        void 미완료_CREDIT_잡은_새_환불_키로_전량_환불되고_끝난_잡은_건드리지_않는다() throws SQLException {
            restrictedFlyway("9").migrate();

            try (Connection c = restrictedConnection()) {
                assertThat(count(c, "SELECT balance FROM member_credit WHERE member_id = 'free-1'"))
                        .isEqualTo(5); // 3 + 미완료 잡 2파일
                assertThat(ids(c, "SELECT CONCAT(ref_id, ':', bucket, ':', amount) FROM credit_transaction"
                        + " WHERE type = 'GENERATION_REFUND'")).containsExactly("job:job-credit:PURCHASED:2");
            }
        }

        // 확장 단계의 약속 — 구버전이 쓰는 월쿼터 구조를 남겨 둔다(블루/그린 배포 창). 제거는 V10(수축 단계).
        @Test
        void 월쿼터_구조는_남겨_둔다() throws SQLException {
            restrictedFlyway("9").migrate();

            try (Connection c = restrictedConnection()) {
                assertThat(count(c, "SELECT file_count FROM generation_usage WHERE member_id = 'sub-a'"
                        + " AND period_key = '" + ACTIVE_KEY + "'")).isEqualTo(2); // 예약 2 해제
                assertThat(ids(c, "SELECT column_name FROM information_schema.columns WHERE table_schema = '"
                        + DATABASE + "' AND table_name = 'quiz_generation_job' AND column_name = 'charge_method'"))
                        .containsExactly("charge_method");
            }
        }

        private static String subscriptionBalanceOf(String memberId) {
            return "SELECT subscription_balance FROM member_credit WHERE member_id = '" + memberId + "'";
        }

        private static String insertSubscription(String memberId, String expiresAtSql) {
            return "INSERT INTO member_subscription (member_id, entitlement, store, environment, expires_at, updated_at)"
                    + " VALUES ('" + memberId + "', 'premium', 'PLAY_STORE', 'PRODUCTION', " + expiresAtSql + ", NOW())";
        }

        private static String insertUsage(String memberId, String periodKey, int fileCount) {
            return "INSERT INTO generation_usage (member_id, period_key, file_count)"
                    + " VALUES ('" + memberId + "', '" + periodKey + "', " + fileCount + ")";
        }

        private static String insertJob(String jobId, String memberId, String status, String chargeMethodSql) {
            return "INSERT INTO quiz_generation_job (job_id, member_id, status, progress, created_at, folder_name,"
                    + " charge_method) VALUES ('" + jobId + "', '" + memberId + "', '" + status + "', 0, NOW(), 'f', "
                    + chargeMethodSql + ")";
        }

        private static String insertJobFile(String jobId, int order) {
            return "INSERT INTO quiz_generation_job_file (job_id, file_order, file_id, file_name, status)"
                    + " VALUES ('" + jobId + "', " + order + ", 'file-" + order + "', 'n', 'PENDING')";
        }
    }

    // DEV-518 — V10(수축 단계): V9 가 남겨 둔 월쿼터 구조를 제거한다. 잔액·원장은 건드리지 않는다.
    @Nested
    class V10_구독_크레딧_수축 {

        @BeforeEach
        void migrateToV9AndSeed() throws SQLException {
            restrictedFlyway("9").migrate();
            try (Connection c = restrictedConnection(); Statement st = c.createStatement()) {
                st.execute("INSERT INTO member_credit (member_id, subscription_balance, balance, updated_at)"
                        + " VALUES ('m1', 4, 7, NOW(6))");
                st.execute("INSERT INTO credit_transaction (member_id, amount, type, bucket, ref_id, created_at)"
                        + " VALUES ('m1', 7, 'SIGNUP', 'PURCHASED', 'm1', NOW(6))");
                st.execute("INSERT INTO generation_usage (member_id, period_key, file_count) VALUES ('m1', 'k', 3)");
            }
        }

        @Test
        void 월쿼터_테이블과_과금_방식_컬럼을_제거하고_잔액과_원장은_그대로_둔다() throws SQLException {
            // V10 까지만 — 이후 V15(토큰 비례 개편 전환)가 잔액을 바꾸므로 수축 단계만 떼어 검증한다
            restrictedFlyway("10").migrate();

            try (Connection c = restrictedConnection()) {
                assertThat(ids(c, "SELECT table_name FROM information_schema.tables WHERE table_schema = '"
                        + DATABASE + "' AND table_name = 'generation_usage'")).isEmpty();
                assertThat(ids(c, "SELECT column_name FROM information_schema.columns WHERE table_schema = '"
                        + DATABASE + "' AND table_name = 'quiz_generation_job' AND column_name = 'charge_method'"))
                        .isEmpty();
                assertThat(ids(c, "SELECT column_name FROM information_schema.columns WHERE table_schema = '"
                        + DATABASE + "' AND table_name = 'member_credit' ORDER BY ordinal_position"))
                        .containsExactly("member_id", "subscription_balance", "balance", "updated_at");
                assertThat(ids(c, "SELECT CONCAT(subscription_balance, ':', balance) FROM member_credit"))
                        .containsExactly("4:7");
                assertThat(count(c, "SELECT COUNT(*) FROM credit_transaction WHERE bucket = 'PURCHASED'")).isEqualTo(1);
            }
        }

        @Test
        void bucket_기본값이_사라져_버킷_없는_INSERT는_거부된다() throws SQLException {
            restrictedFlyway("10").migrate();

            try (Connection c = restrictedConnection(); Statement st = c.createStatement()) {
                org.assertj.core.api.Assertions.assertThatThrownBy(() -> st.execute(
                        "INSERT INTO credit_transaction (member_id, amount, type, ref_id, created_at)"
                                + " VALUES ('m1', 1, 'SIGNUP', 'x', NOW(6))"))
                        .isInstanceOf(SQLException.class);
            }
        }
    }

    // 2026-10 토큰 비례 개편 전환(V15) — 영구 잔액 ×10, 구독 잔액은 ×10 영구 이관(소멸 아님), 음수 부채는 전환 제외.
    @Nested
    class V15_토큰_비례_전환 {

        @BeforeEach
        void migrateToV14AndSeed() throws SQLException {
            restrictedFlyway("14").migrate();
            try (Connection c = restrictedConnection(); Statement st = c.createStatement()) {
                // 영구 7 + 구독 4 — 전환 후 7×10 + 4×10 = 110, 구독 0
                st.execute("INSERT INTO member_credit (member_id, subscription_balance, balance, updated_at)"
                        + " VALUES ('conv-mixed', 4, 7, NOW(6))");
                // 음수 부채(팩 환불 미회수) — 부채를 10배로 불리지 않는다
                st.execute("INSERT INTO member_credit (member_id, subscription_balance, balance, updated_at)"
                        + " VALUES ('conv-debt', 0, -3, NOW(6))");
            }
        }

        @Test
        void 영구_잔액은_10배로_구독_잔액은_영구로_이관되고_원장이_전환을_자체_설명한다() throws SQLException {
            restrictedFlyway("15").migrate();

            try (Connection c = restrictedConnection()) {
                assertThat(ids(c, "SELECT CONCAT(subscription_balance, ':', balance) FROM member_credit"
                        + " WHERE member_id = 'conv-mixed'")).containsExactly("0:110");
                // 원장 — 영구 +9배(63), 구독 소멸(-4), 구독 ×10 이관(+40)
                assertThat(ids(c, "SELECT CONCAT(type, ':', bucket, ':', amount) FROM credit_transaction"
                        + " WHERE member_id = 'conv-mixed' ORDER BY type, ref_id"))
                        .containsExactly(
                                "POLICY_CONVERSION:PURCHASED:63",
                                "POLICY_CONVERSION:PURCHASED:40",
                                "SUBSCRIPTION_EXPIRE:SUBSCRIPTION:-4");
            }
        }

        @Test
        void 음수_부채는_전환하지_않고_원장도_남기지_않는다() throws SQLException {
            restrictedFlyway("15").migrate();

            try (Connection c = restrictedConnection()) {
                assertThat(count(c, "SELECT balance FROM member_credit WHERE member_id = 'conv-debt'"))
                        .isEqualTo(-3);
                assertThat(count(c, "SELECT COUNT(*) FROM credit_transaction WHERE member_id = 'conv-debt'"))
                        .isZero();
            }
        }
    }

    // DEV-626 — V18: 2.0 리포트용 스키마. 신규 테이블 3개 + quiz/review_log nullable 컬럼 5개, FK 없음.
    // 블루/그린 창에서 구버전이 구 컬럼 목록으로 INSERT 하므로 새 컬럼은 전부 NULL 허용이어야 한다.
    @Nested
    class V18_리포트_스키마 {

        @BeforeEach
        void migrateToV17AndSeed() throws SQLException {
            restrictedFlyway("17").migrate();
            try (Connection c = restrictedConnection(); Statement st = c.createStatement()) {
                st.execute(insertFolder("folder-v18", 0));
                st.execute(insertQuiz("quiz-v18", "folder-v18"));
                st.execute("INSERT INTO quiz_choices (quiz_id, choice_order, choice) VALUES ('quiz-v18', 0, 'c0')");
                st.execute("INSERT INTO review_log (id, quiz_id, grade, overdue_days, reviewed_at)"
                        + " VALUES ('log-v18', 'quiz-v18', 'GOOD', 2, '2026-10-01 00:00:00')");
            }
        }

        @Test
        void 기존_퀴즈와_복습_로그는_값이_보존되고_새_컬럼은_NULL_이다() throws SQLException {
            // when
            restrictedFlyway(null).migrate();

            // then
            try (Connection c = restrictedConnection()) {
                assertThat(ids(c, "SELECT CONCAT(quiz_id, ':', question, ':', answer_number, ':', active) FROM quiz"))
                        .containsExactly("quiz-v18:q:1:1");
                assertThat(ids(c, "SELECT CONCAT(id, ':', grade, ':', overdue_days) FROM review_log"))
                        .containsExactly("log-v18:GOOD:2");
                assertThat(count(c, "SELECT COUNT(*) FROM quiz WHERE topic_id IS NULL AND concept_id IS NULL"
                        + " AND evidence_sentence IS NULL")).isEqualTo(1);
                assertThat(count(c, "SELECT COUNT(*) FROM review_log WHERE selected_choice IS NULL AND source IS NULL"))
                        .isEqualTo(1);
                assertThat(count(c, "SELECT COUNT(*) FROM quiz_choices")).isEqualTo(1);
            }
        }

        @Test
        void 구버전_컬럼_목록으로_INSERT_UPDATE_가_그대로_성공한다() throws SQLException {
            // given
            restrictedFlyway(null).migrate();

            // when & then — 블루/그린 창의 구버전(blue) 쓰기
            try (Connection c = restrictedConnection(); Statement st = c.createStatement()) {
                st.execute(insertQuiz("quiz-blue", "folder-v18"));
                st.execute("INSERT INTO review_log (id, quiz_id, grade, overdue_days, reviewed_at)"
                        + " VALUES ('log-blue', 'quiz-blue', 'AGAIN', 0, NOW())");
                st.execute("UPDATE quiz SET question = 'q2', updated_at = NOW() WHERE quiz_id = 'quiz-v18'");
                assertThat(count(c, "SELECT COUNT(*) FROM quiz")).isEqualTo(2);
                assertThat(count(c, "SELECT COUNT(*) FROM review_log")).isEqualTo(2);
            }
        }

        @Test
        void 신규_테이블과_추가_컬럼의_타입과_NULL_허용이_ERD_v8_과_같다() throws SQLException {
            // when — V19(DEV-628)가 quiz 끝에 컬럼을 더 붙이므로 V18 시점 형태를 본다
            restrictedFlyway("18").migrate();

            // then — column_name:column_type:is_nullable (ordinal 순)
            try (Connection c = restrictedConnection()) {
                assertThat(columns(c, "topic")).containsExactly(
                        "topic_id:varchar(36):NO", "folder_id:varchar(36):NO", "file_id:varchar(255):NO",
                        "seq:int:NO", "title:varchar(100):NO", "source_text:mediumtext:NO",
                        "knowledge_type:varchar(20):NO", "created_at:timestamp:NO");
                assertThat(columns(c, "concept")).containsExactly(
                        "concept_id:varchar(36):NO", "topic_id:varchar(36):NO", "name:varchar(255):NO",
                        "definition:text:NO", "created_at:timestamp:NO");
                assertThat(columns(c, "folder_report")).containsExactly(
                        "report_id:varchar(36):NO", "folder_id:varchar(36):NO", "cycle_no:int:NO",
                        "period_start:timestamp:NO", "completed_at:timestamp:YES", "read_at:timestamp:YES");
                assertThat(columns(c, "quiz")).endsWith(
                        "topic_id:varchar(36):YES", "concept_id:varchar(36):YES", "evidence_sentence:text:YES");
                assertThat(columns(c, "review_log")).endsWith(
                        "selected_choice:varchar(2000):YES", "source:varchar(20):YES");
            }
        }

        @Test
        void 인덱스는_구성_컬럼_순서_유일성까지_ERD_v8_과_같다() throws SQLException {
            // when
            restrictedFlyway(null).migrate();

            // then — index_name:seq:column:non_unique
            try (Connection c = restrictedConnection()) {
                assertThat(indexes(c, "topic")).containsExactly(
                        "PRIMARY:1:topic_id:0",
                        "idx_topic_folder_file:1:folder_id:1", "idx_topic_folder_file:2:file_id:1",
                        "idx_topic_folder_file:3:seq:1");
                assertThat(indexes(c, "concept")).containsExactly(
                        "PRIMARY:1:concept_id:0", "idx_concept_topic:1:topic_id:1");
                assertThat(indexes(c, "folder_report")).containsExactly(
                        "PRIMARY:1:report_id:0",
                        "uk_folder_report_cycle:1:folder_id:0", "uk_folder_report_cycle:2:cycle_no:0");
                assertThat(indexes(c, "quiz")).contains(
                        "idx_quiz_topic:1:topic_id:1", "idx_quiz_concept:1:concept_id:1");
            }
        }

        @Test
        void folder_report_는_같은_폴더_같은_획독_번호만_거부한다() throws SQLException {
            // given
            restrictedFlyway(null).migrate();

            // when & then — 진행 중 획독(completed_at NULL) 포함, 다른 번호·다른 폴더는 허용
            try (Connection c = restrictedConnection(); Statement st = c.createStatement()) {
                st.execute(insertReport("r1", "folder-v18", 1, "NULL"));
                st.execute(insertReport("r2", "folder-v18", 2, "NOW()"));
                st.execute(insertReport("r3", "folder-other", 1, "NOW()"));
                org.assertj.core.api.Assertions.assertThatThrownBy(() ->
                                st.execute(insertReport("r4", "folder-v18", 1, "NOW()")))
                        .isInstanceOf(SQLException.class);
                assertThat(count(c, "SELECT COUNT(*) FROM folder_report")).isEqualTo(3);
            }
        }

        private static String insertReport(String id, String folderId, int cycleNo, String completedAtSql) {
            return "INSERT INTO folder_report (report_id, folder_id, cycle_no, period_start, completed_at)"
                    + " VALUES ('" + id + "', '" + folderId + "', " + cycleNo + ", NOW(), " + completedAtSql + ")";
        }

        private static java.util.List<String> columns(Connection c, String table) throws SQLException {
            return ids(c, "SELECT CONCAT(column_name, ':', column_type, ':', is_nullable)"
                    + " FROM information_schema.columns WHERE table_schema = '" + DATABASE + "'"
                    + " AND table_name = '" + table + "' ORDER BY ordinal_position");
        }

        private static java.util.List<String> indexes(Connection c, String table) throws SQLException {
            return ids(c, "SELECT CONCAT(index_name, ':', seq_in_index, ':', column_name, ':', non_unique)"
                    + " FROM information_schema.statistics WHERE table_schema = '" + DATABASE + "'"
                    + " AND table_name = '" + table + "' ORDER BY (index_name = 'PRIMARY') DESC, index_name, seq_in_index");
        }
    }

    @Nested
    class V19_근거_쪽수 {

        @BeforeEach
        void migrateToV18AndSeed() throws SQLException {
            restrictedFlyway("18").migrate();
            try (Connection c = restrictedConnection(); Statement st = c.createStatement()) {
                st.execute(insertFolder("folder-v19", 0));
                st.execute(insertQuiz("quiz-v19", "folder-v19"));
                st.execute("UPDATE quiz SET topic_id = 't1', evidence_sentence = '근거' WHERE quiz_id = 'quiz-v19'");
            }
        }

        @Test
        void 기존_퀴즈는_값이_보존되고_evidence_pages_는_NULL_이다() throws SQLException {
            // when
            restrictedFlyway(null).migrate();

            // then
            try (Connection c = restrictedConnection()) {
                assertThat(ids(c, "SELECT CONCAT(quiz_id, ':', topic_id, ':', evidence_sentence, ':',"
                        + " IFNULL(evidence_pages, 'NULL')) FROM quiz")).containsExactly("quiz-v19:t1:근거:NULL");
            }
        }

        @Test
        void 구버전_컬럼_목록으로_INSERT_가_그대로_성공한다() throws SQLException {
            // given
            restrictedFlyway(null).migrate();

            // when & then — 블루/그린 창의 구버전(blue) 쓰기
            try (Connection c = restrictedConnection(); Statement st = c.createStatement()) {
                st.execute(insertQuiz("quiz-blue", "folder-v19"));
                assertThat(count(c, "SELECT COUNT(*) FROM quiz WHERE evidence_pages IS NULL")).isEqualTo(2);
            }
        }

        @Test
        void evidence_pages_는_quiz_마지막_컬럼이고_varchar_1000_NULL_허용이다() throws SQLException {
            // when
            restrictedFlyway(null).migrate();

            // then
            try (Connection c = restrictedConnection()) {
                assertThat(V18_리포트_스키마.columns(c, "quiz")).endsWith(
                        "evidence_sentence:text:YES", "evidence_pages:varchar(1000):YES");
            }
        }
    }

    // DEV-675 — V21(Java): DEV-674 이전에 저장된 맥 NFD 이름을 NFC 로. 이름 칸만 바꾸고 S3 경로는 그대로 둔다.
    @Nested
    class V21_이름_NFC_정규화 {

        private static final String NFD = "류성";
        private static final String NFC = "류성";

        @BeforeEach
        void migrateToV20AndSeed() throws SQLException {
            restrictedFlyway("20").migrate();
            try (Connection c = restrictedConnection(); Statement st = c.createStatement()) {
                st.execute("INSERT INTO file (id, member_id, name, file_type, file_size, url, created_at)"
                        + " VALUES ('file-1', 'member-1', '" + NFD + ".pdf', 'PDF', 1,"
                        + " 'https://s3/member/member-1/file/c1-" + NFD + ".pdf', NOW())");
                st.execute(insertNamedFolder("folder-nfd", NFD));
                st.execute(insertNamedFolder("folder-nfc", NFC));
                st.execute(insertQuiz("quiz-nfd", "folder-nfd"));
                st.execute("UPDATE quiz SET source_name = '" + NFD + ".pdf' WHERE quiz_id = 'quiz-nfd'");
                st.execute(insertQuiz("quiz-null", "folder-nfd"));
                st.execute("INSERT INTO quiz_generation_job (job_id, member_id, status, progress, created_at, folder_name)"
                        + " VALUES ('job-1', 'member-1', 'COMPLETED', 100, NOW(), '" + NFD + "')");
                st.execute(insertJobFile(0, NFD + ".pdf"));
                st.execute(insertJobFile(1, NFC + ".pdf"));
                st.execute(insertJobFile(2, NFD + "2.pdf"));
                st.execute(insertExam("exam-1", NFD));
                st.execute("INSERT INTO notion_connection (id, member_id, workspace_id, workspace_name, bot_id,"
                        + " access_token, sync_status, created_at)"
                        + " VALUES ('conn-1', 'member-1', 'ws-1', '" + NFD + "', 'bot', 'token', 'SYNCED', NOW())");
                st.execute("INSERT INTO notion_page (id, connection_id, notion_page_id, title, created_at)"
                        + " VALUES ('page-1', 'conn-1', 'np-1', '" + NFD + "', NOW())");
                st.execute("INSERT INTO topic (topic_id, folder_id, file_id, seq, title, source_text, knowledge_type,"
                        + " created_at) VALUES ('topic-1', 'folder-nfd', 'file-1', 0, '" + NFD + "', 's', 'FACT', NOW())");
                st.execute("INSERT INTO concept (concept_id, topic_id, name, definition, created_at)"
                        + " VALUES ('concept-1', 'topic-1', '" + NFD + "', 'd', NOW())");
            }
        }

        @Test
        void 이름_칸의_NFD_값은_NFC_로_바뀐다() throws SQLException {
            // when
            restrictedFlyway(null).migrate();

            // then
            try (Connection c = restrictedConnection()) {
                assertThat(ids(c, "SELECT name FROM file")).containsExactly(NFC + ".pdf");
                assertThat(ids(c, "SELECT name FROM quiz_folder ORDER BY folder_id")).containsExactly(NFC, NFC);
                assertThat(ids(c, "SELECT source_name FROM quiz WHERE quiz_id = 'quiz-nfd'")).containsExactly(NFC + ".pdf");
                assertThat(ids(c, "SELECT folder_name FROM quiz_generation_job")).containsExactly(NFC);
                assertThat(ids(c, "SELECT file_name FROM quiz_generation_job_file ORDER BY file_order"))
                        .containsExactly(NFC + ".pdf", NFC + ".pdf", NFC + "2.pdf");
                assertThat(ids(c, "SELECT name FROM exam")).containsExactly(NFC);
                assertThat(ids(c, "SELECT workspace_name FROM notion_connection")).containsExactly(NFC);
                assertThat(ids(c, "SELECT title FROM notion_page")).containsExactly(NFC);
                assertThat(ids(c, "SELECT title FROM topic")).containsExactly(NFC);
                assertThat(ids(c, "SELECT name FROM concept")).containsExactly(NFC);
            }
        }

        @Test
        void NULL_은_그대로_두고_S3_경로는_바꾸지_않는다() throws SQLException {
            // when
            restrictedFlyway(null).migrate();

            // then
            try (Connection c = restrictedConnection()) {
                assertThat(count(c, "SELECT COUNT(*) FROM quiz WHERE quiz_id = 'quiz-null' AND source_name IS NULL"))
                        .isEqualTo(1);
                assertThat(ids(c, "SELECT url FROM file")).containsExactly("https://s3/member/member-1/file/c1-" + NFD + ".pdf");
            }
        }

        @Test
        void 다시_돌리면_바꿀_행이_없다() throws SQLException {
            // given
            restrictedFlyway(null).migrate();

            // when
            Map<String, Integer> converted;
            try (Connection c = restrictedConnection()) {
                converted = V21__normalize_names_to_nfc.normalizeAll(c, 1000);
            }

            // then
            assertThat(converted).hasSize(10).allSatisfy((column, count) -> assertThat(count).isZero());
        }

        @Test
        void 페이지_경계를_넘어도_NFD_행만_빠짐없이_센다() throws SQLException {
            // when — 페이지 2행: quiz_folder 2행, job_file 복합 PK 3행이 페이지를 넘긴다
            Map<String, Integer> converted;
            try (Connection c = restrictedConnection()) {
                converted = V21__normalize_names_to_nfc.normalizeAll(c, 2);
            }

            // then
            assertThat(converted).containsEntry("quiz_folder.name", 1)
                    .containsEntry("quiz_generation_job_file.file_name", 2)
                    .containsEntry("quiz.source_name", 1)
                    .containsEntry("file.name", 1);
            try (Connection c = restrictedConnection()) {
                assertThat(count(c, "SELECT COUNT(*) FROM quiz_generation_job_file WHERE file_name LIKE '%" + NFC + "%'"))
                        .isEqualTo(3);
            }
        }

        private static String insertNamedFolder(String id, String name) {
            return "INSERT INTO quiz_folder (folder_id, member_id, name, active, created_at, updated_at, is_deleted, is_example)"
                    + " VALUES ('" + id + "', 'member-1', '" + name + "', 1, NOW(), NOW(), 0, 0)";
        }

        private static String insertJobFile(int order, String fileName) {
            return "INSERT INTO quiz_generation_job_file (job_id, file_order, file_id, file_name, status)"
                    + " VALUES ('job-1', " + order + ", 'file-" + order + "', '" + fileName + "', 'COMPLETED')";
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
