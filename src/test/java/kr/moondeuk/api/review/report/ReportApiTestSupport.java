package kr.moondeuk.api.review.report;

import kr.moondeuk.api.review.quiz.domain.Quiz;
import kr.moondeuk.api.review.quiz.domain.QuizCommand;
import kr.moondeuk.api.review.quiz.domain.QuizFolder;
import kr.moondeuk.api.review.quiz.domain.QuizFolderSource;
import kr.moondeuk.api.review.quiz.domain.SourceType;
import kr.moondeuk.api.review.quiz.repository.QuizFolderRepository;
import kr.moondeuk.api.review.report.domain.FolderReport;
import kr.moondeuk.api.review.report.domain.FolderReportRepository;
import kr.moondeuk.api.review.reviewlog.domain.Grade;
import kr.moondeuk.api.review.reviewlog.domain.ReviewLog;
import kr.moondeuk.api.review.reviewlog.domain.ReviewSource;
import kr.moondeuk.api.review.reviewlog.repository.ReviewLogRepository;
import kr.moondeuk.api.review.topic.domain.Concept;
import kr.moondeuk.api.review.topic.domain.ConceptRepository;
import kr.moondeuk.api.review.topic.domain.KnowledgeType;
import kr.moondeuk.api.review.topic.domain.Topic;
import kr.moondeuk.api.review.topic.domain.TopicRepository;
import kr.moondeuk.api.support.AbstractApiIntegrationTest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.ResultActions;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * 리포트 API 통합 테스트 공용 시드(DEV-631·671).
 *
 * <p>{@link #seedCompletedCycle(String)} 는 회원에게 프리미엄을 준다 — 무료 회원은 체험 전 모든 리포트가 TEASER 라
 * 집계 검증이 막힌다. 열람 제한 자체는 {@link #seedFreeCompletedCycle(String)} 로 무료 회원을 시드해 검증한다.
 *
 * <p>기본 시드: 주제 2개(각 개념·퀴즈 2개), 회독 기간 2026-10-05T00:00Z ~ 10-13T00:00Z(KST 9일).
 * 풀이: q1 정답(10-06), q2 오답(10-06), q3 정답(10-07), q4 정답(10-08) → 전체 4 중 3 정답,
 * 주제A 1/2 · 주제B 2/2, 풀이한 날 3일.
 */
abstract class ReportApiTestSupport extends AbstractApiIntegrationTest {

    static final Instant PERIOD_START = Instant.parse("2026-10-05T00:00:00Z");
    static final Instant COMPLETED_AT = Instant.parse("2026-10-13T00:00:00Z");

    @Autowired
    QuizFolderRepository quizFolderRepository;

    @Autowired
    TopicRepository topicRepository;

    @Autowired
    ConceptRepository conceptRepository;

    @Autowired
    FolderReportRepository folderReportRepository;

    @Autowired
    ReviewLogRepository reviewLogRepository;

    @Autowired
    JdbcTemplate jdbcTemplate;

    record Seed(String token, String folderId, String reportId, List<Quiz> quizzes) {
    }

    Seed seedCompletedCycle(String subject) throws Exception {
        Seed seed = seedFreeCompletedCycle(subject);
        giveSubscription(subjectOf(seed.token()), Instant.now().plus(java.time.Duration.ofDays(30)));
        return seed;
    }

    /** 무료 회원(구독 없음) — 열람 제한(TEASER·무료 체험) 검증용. */
    Seed seedFreeCompletedCycle(String subject) throws Exception {
        return seedCompletedCycle(login(subject), "리포트폴더", COMPLETED_AT);
    }

    /** 같은 회원에게 폴더를 하나 더 시드할 때 — 첫 회독 리포트의 완료 시각만 바꾼다. */
    Seed seedCompletedCycle(String token, String folderName, Instant completedAt) {
        String memberId = subjectOf(token);

        QuizFolder folder = QuizFolder.create(memberId, folderName,
                List.of(new QuizFolderSource("file-1", SourceType.FILE)),
                List.of(quizCommand(1), quizCommand(2), quizCommand(3), quizCommand(4))).folder();
        quizFolderRepository.save(folder);
        List<Quiz> quizzes = folder.getQuizzes();

        Topic topicA = Topic.create(folder.getId(), "file-1", 0, "주제A", "원문A", KnowledgeType.FACT, Instant.now());
        Topic topicB = Topic.create(folder.getId(), "file-1", 1, "주제B", "원문B", KnowledgeType.FACT, Instant.now());
        topicRepository.saveAll(List.of(topicA, topicB));
        conceptRepository.saveAll(List.of(
                concept(topicA, quizzes.get(0), "개념A1", "정의A1"),
                concept(topicA, quizzes.get(1), "개념A2", "정의A2"),
                concept(topicB, quizzes.get(2), "개념B1", "정의B1"),
                concept(topicB, quizzes.get(3), "개념B2", "정의B2")));
        jdbcTemplate.update("UPDATE quiz SET topic_id = ? WHERE quiz_id IN (?, ?)",
                topicA.getId(), quizzes.get(0).getId(), quizzes.get(1).getId());
        jdbcTemplate.update("UPDATE quiz SET topic_id = ? WHERE quiz_id IN (?, ?)",
                topicB.getId(), quizzes.get(2).getId(), quizzes.get(3).getId());

        saveLog(quizzes.get(0).getId(), Grade.GOOD, Instant.parse("2026-10-06T01:00:00Z"), null);
        saveLog(quizzes.get(1).getId(), Grade.AGAIN, Instant.parse("2026-10-06T05:00:00Z"),
                wrongChoiceOf(quizzes.get(1)));
        saveLog(quizzes.get(2).getId(), Grade.GOOD, Instant.parse("2026-10-07T01:00:00Z"), null);
        saveLog(quizzes.get(3).getId(), Grade.GOOD, Instant.parse("2026-10-08T01:00:00Z"), null);

        FolderReport report = FolderReport.start(folder.getId(), 1, PERIOD_START).complete(completedAt);
        folderReportRepository.save(report);
        return new Seed(token, folder.getId(), report.getId(), quizzes);
    }

    /** 2회독(기간 10-13~10-20): q1만 오답, 나머지 정답 → 4 중 3 정답, 주제A 1/2. */
    String seedSecondCycle(Seed seed) {
        return seedSecondCycle(seed, COMPLETED_AT);
    }

    String seedSecondCycle(Seed seed, Instant periodStart) {
        saveLog(seed.quizzes().get(0).getId(), Grade.AGAIN, Instant.parse("2026-10-15T01:00:00Z"),
                wrongChoiceOf(seed.quizzes().get(0)));
        saveLog(seed.quizzes().get(1).getId(), Grade.GOOD, Instant.parse("2026-10-15T02:00:00Z"), null);
        saveLog(seed.quizzes().get(2).getId(), Grade.GOOD, Instant.parse("2026-10-16T01:00:00Z"), null);
        saveLog(seed.quizzes().get(3).getId(), Grade.GOOD, Instant.parse("2026-10-16T02:00:00Z"), null);
        FolderReport second = FolderReport.start(seed.folderId(), 2, periodStart)
                .complete(Instant.parse("2026-10-20T00:00:00Z"));
        folderReportRepository.save(second);
        return second.getId();
    }

    /** 구독 활성/만료 상태를 직접 재현 — 쓰기 경로(RevenueCat 웹훅)는 관심사가 아니다. */
    void giveSubscription(String memberId, Instant expiresAt) {
        jdbcTemplate.update(
                "INSERT INTO member_subscription (member_id, entitlement, store, environment, expires_at, updated_at) "
                        + "VALUES (?, 'premium', 'APP_STORE', 'PRODUCTION', ?, ?) "
                        + "ON DUPLICATE KEY UPDATE expires_at = VALUES(expires_at)",
                memberId, Timestamp.from(expiresAt), Timestamp.from(Instant.now()));
    }

    QuizCommand quizCommand(int n) {
        return new QuizCommand("질문" + n, "정답" + n,
                List.of("정답" + n, "오답" + n + "-1", "오답" + n + "-2", "오답" + n + "-3"),
                "file-1", "소스", SourceType.FILE, null, null, "근거" + n, null);
    }

    Concept concept(Topic topic, Quiz quiz, String name, String definition) {
        Concept concept = Concept.create(topic.getId(), name, definition, Instant.now());
        jdbcTemplate.update("UPDATE quiz SET concept_id = ? WHERE quiz_id = ?", concept.getId(), quiz.getId());
        return concept;
    }

    void saveLog(String quizId, Grade grade, Instant reviewedAt, String selectedChoice) {
        reviewLogRepository.save(ReviewLog.reconstitute(UUID.randomUUID().toString(), quizId, grade,
                0, reviewedAt, selectedChoice, ReviewSource.APP));
    }

    static String wrongChoiceOf(Quiz quiz) {
        return quiz.getChoices().stream()
                .filter(choice -> !choice.equals(quiz.getAnswer()))
                .findFirst().orElseThrow();
    }

    ResultActions freeTrial(String token, String reportId) throws Exception {
        return mockMvc.perform(post("/api/reviews/reports/" + reportId + "/free-trial")
                .header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON));
    }

    ResultActions detail(String token, String reportId) throws Exception {
        return mockMvc.perform(get("/api/reviews/reports/" + reportId)
                .header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON));
    }
}
