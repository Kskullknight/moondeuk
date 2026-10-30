package kr.moondeuk.api.review.report;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.jayway.jsonpath.JsonPath;
import kr.moondeuk.api.review.generation.infrastructure.ai.LlmClient;
import kr.moondeuk.api.review.quiz.domain.Quiz;
import kr.moondeuk.api.review.quiz.domain.QuizCommand;
import kr.moondeuk.api.review.quiz.domain.QuizFolder;
import kr.moondeuk.api.review.reviewlog.domain.Grade;
import kr.moondeuk.api.support.FailableReportFreeTrialRepository;
import kr.moondeuk.api.support.FakeLlmClient;
import kr.moondeuk.api.support.RecordingPostHogAnalytics;
import kr.moondeuk.api.support.RecordingReminderSender;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * DEV-634 약점 기반 후속 퀴즈 재생성 API 테스트 공용 시드·스텁·DB 조회.
 *
 * <p>기본 시드({@link #seedRegenerableCycle(String)})는 {@link ReportApiTestSupport#seedCompletedCycle(String)} 그대로 —
 * 퀴즈 4개(개념 A1·A2·B1·B2), q2 만 AGAIN → 약점 개념 W=1(A2), N=4. 주제 원문은 LLM 스텁의 근거 문장과 맞춘다
 * (단계 생성의 근거 미매칭 탈락을 피하려면 evidence 가 topic.source_text 안에 있어야 한다).
 *
 * <p>LLM 스텁 계약: 재생성의 LLM 호출은 {@code LlmClient.completeStructured(schemaName="quizzes_with_evidence")}(단계 생성) 또는
 * {@code generateQuizCommands*}(통째 생성) 중 하나여야 한다 — 둘 다 같은 문항 목록을 돌려주도록 함께 등록한다.
 * 비동기 잡은 ApiTestConfig 가 요청 스레드에서 돌리므로 POST 202 응답 직후 잡은 끝나 있다.
 */
abstract class WeakRegenerationApiTestSupport extends ReportApiTestSupport {

    static final String SOURCE_TEXT = "문득은 복습 앱이다. 퀴즈는 보기 네 개로 이루어진다.";
    static final String EVIDENCE = "문득은 복습 앱이다.";
    static final List<QuizCommand> DEFAULT_REGENERATED = List.of(
            new QuizCommand("문득은 무엇인가?", "복습 앱", List.of("복습 앱", "게임", "지도", "은행")),
            new QuizCommand("퀴즈 보기는 몇 개인가?", "네 개", List.of("네 개", "한 개", "두 개", "세 개")));

    @Autowired
    @Qualifier("sdkBedrockLlmClient")
    LlmClient llmClient;

    @Autowired
    RecordingReminderSender recordingSender;

    @Autowired
    PlatformTransactionManager transactionManager;

    @Autowired
    FailableReportFreeTrialRepository failableFreeTrial;

    @Autowired
    RecordingPostHogAnalytics recordingAnalytics;

    final ObjectMapper objectMapper = new ObjectMapper();

    @BeforeEach
    void resetRegenerationFakes() {
        FakeLlmClient fake = fakeLlm();
        fake.error = null;
        fake.failNext = false;
        fake.structuredResponses.clear();
        fake.structuredErrors.clear();
        fake.structuredPrompts.clear();
        stubLlmQuizzes(DEFAULT_REGENERATED);
        recordingSender.reset();
        recordingAnalytics.reset();
        failableFreeTrial.failNextMarkRegenerated = false;
    }

    /**
     * FakeLlmClient 는 컨텍스트 공유 싱글턴이다 — 여기서 바꾼 commands·error·structuredResponses 가
     * 같은 컨텍스트를 쓰는 다른 테스트 클래스(예: 워크벤치 실행 테스트)로 새지 않게 기본값으로 되돌린다.
     */
    @AfterEach
    void restoreSharedLlmFake() {
        FakeLlmClient fake = fakeLlm();
        fake.commands = new FakeLlmClient().commands;
        fake.error = null;
        fake.failNext = false;
        fake.structuredResponses.clear();
        fake.structuredErrors.clear();
        fake.structuredPrompts.clear();
    }

    FakeLlmClient fakeLlm() {
        return (FakeLlmClient) llmClient;
    }

    // --- 시드 ---

    /** 프리미엄 회원의 완료된 1회독(q2 AGAIN → 약점 A2). 주제 원문을 스텁 근거와 맞춘다. */
    Seed seedRegenerableCycle(String subject) throws Exception {
        Seed seed = seedCompletedCycle(subject);
        alignSourceText(seed.folderId());
        return seed;
    }

    /** 무료 회원(구독 없음) 버전. */
    Seed seedFreeRegenerableCycle(String subject) throws Exception {
        Seed seed = seedFreeCompletedCycle(subject);
        alignSourceText(seed.folderId());
        return seed;
    }

    /**
     * 기본 시드 + 주제A/개념A1 에 풀이 기록 없는 5번째 퀴즈 → N=5, W=1 → 약점 2·정상 3 슬롯.
     * 정상 개념 3개(A1·B1·B2)가 모두 LLM 에 올라가야 하는 프롬프트 테스트용 — N=4 면 §B 슬롯 규칙이 하나를 떨어뜨린다.
     * 안 푼 퀴즈는 약점·정상 판정에 영향이 없다.
     */
    Seed seedRegenerableCycleWithExtraQuiz(String subject) throws Exception {
        Seed seed = seedRegenerableCycle(subject);
        // findById 가 lazy quizzes 컬렉션을 매핑하므로 세션(트랜잭션) 안에서 읽고 저장한다
        Quiz extra = new TransactionTemplate(transactionManager).execute(status -> {
            QuizFolder folder = quizFolderRepository.findById(seed.folderId()).orElseThrow();
            Quiz added = folder.addQuiz(quizCommand(5));
            quizFolderRepository.save(folder);
            return added;
        });
        Map<String, Object> first = jdbcTemplate.queryForMap(
                "SELECT topic_id, concept_id FROM quiz WHERE quiz_id = ?", seed.quizzes().get(0).getId());
        jdbcTemplate.update("UPDATE quiz SET topic_id = ?, concept_id = ? WHERE quiz_id = ?",
                first.get("topic_id"), first.get("concept_id"), extra.getId());
        List<Quiz> quizzes = new ArrayList<>(seed.quizzes());
        quizzes.add(extra);
        return new Seed(seed.token(), seed.folderId(), seed.reportId(), quizzes);
    }

    void alignSourceText(String folderId) {
        jdbcTemplate.update("UPDATE topic SET source_text = ? WHERE folder_id = ?", SOURCE_TEXT, folderId);
    }

    /** 리포트 창의 유일한 오답(q2)을 정답으로 바꿔 약점 개념이 없는 리포트를 만든다. */
    void makeAllCorrect(Seed seed) {
        jdbcTemplate.update("UPDATE review_log SET grade = 'GOOD', selected_choice = NULL WHERE quiz_id = ?",
                seed.quizzes().get(1).getId());
    }

    /**
     * 진행 중 재생성 잡을 DB 로 재현한다 — 잡은 테스트 컨텍스트에서 동기 실행돼 자연히는 관찰할 수 없다.
     * quiz_generation_job.mode/target_folder_id/source_report_id, quiz_folder.regeneration_job_id 는 V23 컬럼.
     */
    String insertRunningRegenerationJob(String memberId, String folderId, String reportId) {
        String jobId = UUID.randomUUID().toString();
        jdbcTemplate.update("INSERT INTO quiz_generation_job (job_id, member_id, status, progress, folder_name, "
                        + "created_at, mode, target_folder_id, source_report_id) "
                        + "VALUES (?, ?, 'RUNNING', 10, '리포트폴더', ?, 'REGENERATE', ?, ?)",
                jobId, memberId, Timestamp.from(Instant.now()), folderId, reportId);
        jdbcTemplate.update("UPDATE quiz_folder SET regeneration_job_id = ? WHERE folder_id = ?", jobId, folderId);
        return jobId;
    }

    String memberWithFcmToken(String subject) throws Exception {
        String token = login(subject);
        mockMvc.perform(post("/api/push/tokens")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"platform\":\"ANDROID\",\"kind\":\"FCM\",\"token\":\"tok-"
                                + UUID.randomUUID() + "\"}"))
                .andExpect(status().isNoContent());
        return token;
    }

    void disableReminder(String token) throws Exception {
        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                        .put("/api/push/reminder-setting")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"enabled\":false}"))
                .andExpect(status().isNoContent());
    }

    // --- LLM 스텁 ---

    /** 재생성 LLM 이 돌려줄 문항 — 단계 생성(quizzes_with_evidence)·통째 생성(commands) 양쪽에 같은 목록을 등록한다. */
    void stubLlmQuizzes(List<QuizCommand> quizzes) {
        FakeLlmClient fake = fakeLlm();
        fake.commands = quizzes;
        ObjectNode root = objectMapper.createObjectNode();
        ArrayNode array = root.putArray("quizzes");
        for (QuizCommand quiz : quizzes) {
            ObjectNode node = array.addObject();
            node.put("conceptIndex", 1);
            node.put("question", quiz.question());
            node.put("answer", quiz.answer());
            ArrayNode choices = node.putArray("choices");
            quiz.choices().forEach(choices::add);
            node.put("negative", false);
            node.put("evidence", EVIDENCE);
        }
        fake.structuredResponses.put("quizzes_with_evidence", new ArrayDeque<>(List.of(root.toString())));
    }

    /** 이번 테스트에서 단계 생성(quizzes_with_evidence)으로 보낸 사용자 프롬프트들(호출 순). */
    List<String> generateUserPrompts() {
        String prefix = GENERATE_SCHEMA + "\n";
        return fakeLlm().structuredPrompts.stream()
                .filter(p -> p.startsWith(prefix))
                .map(p -> p.substring(prefix.length()))
                .toList();
    }

    static final String GENERATE_SCHEMA = "quizzes_with_evidence";
    /** 약점 묶음 프롬프트의 학습 기록 머리말 — 약점·정상 묶음을 가르는 기준. */
    static final String LEARNING_RECORD_HEADER = "[학습 기록 — 이 학습자가 틀린 문항]";

    /** 진행 중(RUNNING) GENERATE 잡 행 — 재기동 복구 회귀 확인용. */
    String insertRunningGenerateJob(String memberId) {
        String jobId = UUID.randomUUID().toString();
        jdbcTemplate.update("INSERT INTO quiz_generation_job (job_id, member_id, status, progress, folder_name, "
                        + "created_at, mode) VALUES (?, ?, 'RUNNING', 10, '일반 생성', ?, 'GENERATE')",
                jobId, memberId, Timestamp.from(Instant.now()));
        return jobId;
    }

    String jobStatus(String jobId) {
        return jdbcTemplate.queryForObject(
                "SELECT status FROM quiz_generation_job WHERE job_id = ?", String.class, jobId);
    }

    /** LLM 이 문항을 하나도 돌려주지 않는다 → 잡 FAILED(REGENERATION_EMPTY). */
    void stubLlmEmpty() {
        stubLlmQuizzes(List.of());
    }

    /** LLM 호출이 예외로 끝난다 → 잡 FAILED, 폴더 무손상. */
    void stubLlmFailure() {
        fakeLlm().error = new RuntimeException("LLM 호출 실패(테스트 주입)");
    }

    // --- API ---

    ResultActions regenerate(String token, String reportId) throws Exception {
        return mockMvc.perform(post("/api/reviews/reports/" + reportId + "/regenerate")
                .header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON));
    }

    /** 202 를 확인하고 jobId 를 돌려준다. folderId 는 리포트의 폴더여야 한다. */
    String regenerateAccepted(String token, Seed seed) throws Exception {
        MvcResult result = regenerate(token, seed.reportId())
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.jobId").isNotEmpty())
                .andExpect(jsonPath("$.folderId").value(seed.folderId()))
                .andReturn();
        return JsonPath.read(result.getResponse().getContentAsString(), "$.jobId");
    }

    ResultActions job(String token, String jobId) throws Exception {
        return mockMvc.perform(get("/api/reviews/jobs/" + jobId)
                .header("Authorization", "Bearer " + token));
    }

    ResultActions attempt(String token, String quizId, Grade grade) throws Exception {
        return mockMvc.perform(post("/api/reviews/cards/" + quizId + "/attempt")
                .header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"grade\":\"" + grade.name() + "\",\"source\":\"APP\"}"));
    }

    ResultActions complete(String token, String quizId, Grade grade) throws Exception {
        return mockMvc.perform(post("/api/reviews/cards/" + quizId + "/complete")
                .header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"grade\":\"" + grade.name() + "\",\"source\":\"APP\"}"));
    }

    // --- DB 조회 ---

    /** 폴더의 활성(미삭제)·개념 있는 퀴즈 id. */
    List<String> activeConceptQuizIds(String folderId) {
        return jdbcTemplate.queryForList(
                "SELECT quiz_id FROM quiz WHERE folder_id = ? AND is_deleted = 0 AND concept_id IS NOT NULL",
                String.class, folderId);
    }

    int countActiveQuizzes(String folderId) {
        return jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM quiz WHERE folder_id = ? AND is_deleted = 0", Integer.class, folderId);
    }

    boolean isDeleted(String quizId) {
        return jdbcTemplate.queryForObject("SELECT is_deleted FROM quiz WHERE quiz_id = ?", Boolean.class, quizId);
    }

    String conceptIdOf(String quizId) {
        return jdbcTemplate.queryForObject("SELECT concept_id FROM quiz WHERE quiz_id = ?", String.class, quizId);
    }

    String answerOf(String quizId) {
        int answerNumber = jdbcTemplate.queryForObject(
                "SELECT answer_number FROM quiz WHERE quiz_id = ?", Integer.class, quizId);
        List<String> choices = jdbcTemplate.queryForList(
                "SELECT choice FROM quiz_choices WHERE quiz_id = ? ORDER BY choice_order", String.class, quizId);
        return choices.get(answerNumber);
    }

    List<String> folderConceptIds(String folderId) {
        return jdbcTemplate.queryForList(
                "SELECT c.concept_id FROM concept c JOIN topic t ON t.topic_id = c.topic_id WHERE t.folder_id = ?",
                String.class, folderId);
    }

    int reviewLogCount(String quizId) {
        return jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM review_log WHERE quiz_id = ?", Integer.class, quizId);
    }

    Object regeneratedAt(String folderId) {
        return jdbcTemplate.queryForMap(
                "SELECT regenerated_at FROM quiz_folder WHERE folder_id = ?", folderId).get("regenerated_at");
    }

    /** UTC 벽시계로 읽는다 — period_start·reviewed_at 과 같은 방식으로 비교하기 위해. */
    LocalDateTime regeneratedAtUtc(String folderId) {
        return jdbcTemplate.queryForObject(
                "SELECT regenerated_at FROM quiz_folder WHERE folder_id = ?", LocalDateTime.class, folderId);
    }

    Object regenerationJobId(String folderId) {
        return jdbcTemplate.queryForMap(
                "SELECT regeneration_job_id FROM quiz_folder WHERE folder_id = ?", folderId).get("regeneration_job_id");
    }

    Object freeTrialRegeneratedAt(String memberId) {
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                "SELECT regenerated_at FROM report_free_trial WHERE member_id = ?", memberId);
        return rows.isEmpty() ? null : rows.get(0).get("regenerated_at");
    }

    /** 폴더를 대상으로 한 REGENERATE 잡 행들(job_id·status·failure_code·source_report_id). */
    List<Map<String, Object>> regenerationJobs(String folderId) {
        return jdbcTemplate.queryForList(
                "SELECT job_id, status, failure_code, source_report_id FROM quiz_generation_job "
                        + "WHERE mode = 'REGENERATE' AND target_folder_id = ?", folderId);
    }

    int inProgressReportCount(String folderId) {
        return jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM folder_report WHERE folder_id = ? AND completed_at IS NULL",
                Integer.class, folderId);
    }

    int creditBalance(String memberId) {
        List<Integer> rows = jdbcTemplate.queryForList(
                "SELECT balance FROM member_credit WHERE member_id = ?", Integer.class, memberId);
        return rows.isEmpty() ? 0 : rows.get(0);
    }

    int creditTransactionCount(String memberId) {
        return jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM credit_transaction WHERE member_id = ?", Integer.class, memberId);
    }

    static Instant utc(LocalDateTime wallClock) {
        return wallClock.toInstant(ZoneOffset.UTC);
    }
}
