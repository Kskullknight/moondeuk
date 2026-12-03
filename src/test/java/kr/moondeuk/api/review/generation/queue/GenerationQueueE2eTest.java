package kr.moondeuk.api.review.generation.queue;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;

import com.jayway.jsonpath.JsonPath;

import kr.moondeuk.api.content.domain.Content;
import kr.moondeuk.api.content.domain.FileType;
import kr.moondeuk.api.content.repository.ContentRepository;
import kr.moondeuk.api.review.generation.exception.InvalidQuizChoicesException;
import kr.moondeuk.api.review.generation.infrastructure.ai.LlmClient;
import kr.moondeuk.api.review.generation.infrastructure.ai.splitter.pdf.PdfFixtures;
import kr.moondeuk.api.review.generation.queue.application.GenerationQueues;
import kr.moondeuk.api.shared.infrastructure.queue.InMemoryTaskQueue;
import kr.moondeuk.api.shared.infrastructure.queue.TaskQueue;
import kr.moondeuk.api.support.AbstractApiIntegrationTest;
import kr.moondeuk.api.support.FakeLlmClient;
import kr.moondeuk.api.support.FakeS3ContentReader;
import kr.moondeuk.api.support.ToggleableQueueLaunchPolicy;

// 생성 큐 경로 종단(DEV-694) — POST /api/reviews 로 시작한 잡이 큐 단계를 거치며, 첫 묶음이 필터를 통과하는 순간 사용자가
// 폴더를 열어 문항을 본다(잡은 아직 RUNNING). 그동안 폴더는 "만드는 중"이라 편집이 막히고, 마지막 묶음이 끝나면 잡이 성공한다.
// 큐는 인메모리(수동 드레인)라 단계마다 직접 흘린다. 실 Bedrock·S3 없음(ApiTestConfig 페이크).
class GenerationQueueE2eTest extends AbstractApiIntegrationTest {

    @Autowired
    ToggleableQueueLaunchPolicy queuePolicy;

    @Autowired
    TaskQueue taskQueue;

    @Autowired
    ContentRepository contentRepository;

    @Autowired
    FakeS3ContentReader s3ContentReader;

    @Autowired
    @Qualifier("sdkBedrockLlmClient")
    LlmClient llmClient;

    @Autowired
    JdbcTemplate jdbcTemplate;

    private InMemoryTaskQueue queue;
    private FakeLlmClient fake;

    private static final String TEXT = "TCP 는 연결형 프로토콜이다. UDP 는 비연결형 프로토콜이다.";

    @BeforeEach
    void setUp() {
        queuePolicy.enable();
        queue = (InMemoryTaskQueue) taskQueue;
        queue.clear();
        fake = (FakeLlmClient) llmClient;
        fake.structuredResponses.clear();
        fake.structuredErrors.clear();
        // 개념 11개 → 묶음 2개(10 + 1). 묶음마다 문항 1개 생성·유지
        StringBuilder concepts = new StringBuilder();
        for (int i = 1; i <= 11; i++) {
            concepts.append(i == 1 ? "" : ",").append("\"개념").append(i).append(": 정의\"");
        }
        respond("concepts", "{\"title\":\"전송 계층\",\"learningGoal\":\"TCP·UDP\",\"concepts\":[" + concepts + "]}");
        String quiz = """
                {"quizzes":[{"conceptIndex":1,"question":"%s","answer":"연결형",
                  "choices":["연결형","비연결형","무상태","브로드캐스트"],"negative":false,"evidence":"TCP 는 연결형 프로토콜이다."}]}
                """;
        respond("quizzes_with_evidence", quiz.formatted("TCP 의 연결 방식은?"), quiz.formatted("TCP 는 어떤 프로토콜?"));
        String keep = "{\"verdicts\":[{\"quiz\":1,\"keep\":true,\"reason\":\"ok\",\"score\":90}]}";
        respond("quiz_filter", keep, keep);
    }

    @AfterEach
    void tearDown() {
        queuePolicy.disable();
        fake.structuredResponses.clear();
        fake.structuredErrors.clear();
    }

    private void respond(String schema, String... jsons) {
        fake.structuredResponses.put(schema, new ArrayDeque<>(List.of(jsons)));
    }

    @Test
    void 첫_묶음이_필터를_통과하면_잡이_끝나기_전에_폴더에서_문항을_볼_수_있다() throws Exception {
        // given
        String accessToken = login("sub-queue-e2e");
        String memberId = subjectOf(accessToken);
        String url = "https://test-bucket.s3.us-east-1.amazonaws.com/member/" + memberId + "/net.md";
        s3ContentReader.register(url, TEXT.getBytes(StandardCharsets.UTF_8));
        Content content = contentRepository.save(Content.create("md-queue-1", memberId, "net.md", FileType.MD, 1L, url));
        contentRepository.updateLlmInputTokens(content.getId(), 1_000);

        // when — 생성 요청: 큐 런처가 폴더를 먼저 만들고 파일 준비 메시지를 낸다
        String response = mockMvc.perform(post("/api/reviews")
                        .header("Authorization", "Bearer " + accessToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"folders\":[{\"fileIds\":[\"" + content.getId() + "\"]}]}"))
                .andExpect(status().isAccepted())
                .andReturn().getResponse().getContentAsString();
        String jobId = JsonPath.read(response, "$.jobs[0].jobId");
        String jobJson = mockMvc.perform(get("/api/reviews/jobs/" + jobId).header("Authorization", "Bearer " + accessToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("RUNNING"))
                .andReturn().getResponse().getContentAsString();
        String folderId = JsonPath.read(jobJson, "$.folderId");
        assertThat(folderId).isNotBlank();

        // 준비 → 청킹 → 개념(묶음 2개) → 생성 2건 → 첫 묶음 필터
        queue.drain(GenerationQueues.PREPARE_FILE);
        queue.drain(GenerationQueues.CHUNK_INPUT);
        queue.drain(GenerationQueues.CONCEPT);
        assertThat(queue.drain(GenerationQueues.GENERATE)).isEqualTo(2);
        // 필터 큐에는 이 퀴즈 생성 작업의 묶음 하나만 선다 — 워커가 꺼낼 때 다음 묶음이 선다
        assertThat(queue.pending(GenerationQueues.FILTER)).hasSize(1);
        queue.deliverNext(GenerationQueues.FILTER);

        // then — 잡은 RUNNING 인데 폴더에 첫 문항이 보이고, 폴더는 만드는 중이라 편집이 막힌다
        mockMvc.perform(get("/api/quiz-folders/" + folderId + "/quizzes").header("Authorization", "Bearer " + accessToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.quizzes.length()").value(1));
        mockMvc.perform(get("/api/reviews/jobs/" + jobId).header("Authorization", "Bearer " + accessToken))
                .andExpect(jsonPath("$.status").value("RUNNING"))
                .andExpect(jsonPath("$.folderId").value(folderId));
        mockMvc.perform(get("/api/quiz-folders").header("Authorization", "Bearer " + accessToken))
                .andExpect(jsonPath("$.folders[0].generating").value(true))
                .andExpect(jsonPath("$.folders[0].generationJobId").value(jobId));
        mockMvc.perform(patch("/api/quiz-folders/" + folderId)
                        .header("Authorization", "Bearer " + accessToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"새 이름\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("FOLDER_GENERATING"));

        // 마지막 묶음 → 청크·파일·잡 마무리
        queue.deliverNext(GenerationQueues.FILTER);
        mockMvc.perform(get("/api/reviews/jobs/" + jobId).header("Authorization", "Bearer " + accessToken))
                .andExpect(jsonPath("$.status").value("SUCCEEDED"))
                .andExpect(jsonPath("$.progress").value(100))
                .andExpect(jsonPath("$.folderId").value(folderId));
        mockMvc.perform(get("/api/quiz-folders").header("Authorization", "Bearer " + accessToken))
                .andExpect(jsonPath("$.folders[0].generating").value(false))
                .andExpect(jsonPath("$.folders[0].quizCount").value(2));

        // 마지막 필터 메시지가 다시 와도(ACK 유실) 문항이 늘지 않는다
        queue.redeliverLast(GenerationQueues.FILTER);
        mockMvc.perform(get("/api/quiz-folders").header("Authorization", "Bearer " + accessToken))
                .andExpect(jsonPath("$.folders[0].quizCount").value(2));
    }

    // DEV-698: 생성 중에는 회독 판정을 건너뛴다 — 잡이 성공해 표식이 풀리는 순간 한 번 판정해야, 다 풀어 둔 문제집이 멈추지 않는다
    @Test
    void 생성_중에_다_푼_문제집은_마지막_묶음이_0문항으로_끝나_잡이_성공하면_추가_채점_없이_회독이_완료된다() throws Exception {
        // given — 첫 묶음 1문항은 공개되고, 마지막 묶음은 필터 단계에서 영구 실패해 0문항으로 끝난다
        // (필터는 개념이 통째로 비면 상위 문항을 보충하므로 "전부 걸러짐"은 묶음 실패로 재현한다)
        String accessToken = login("sub-queue-cycle-done");
        String[] started = startUntilFirstBatchPublished(accessToken, "md-queue-cycle-1");
        String jobId = started[0];
        String folderId = started[1];
        grade(accessToken, onlyQuizId(accessToken, folderId));
        assertThat(completedReports(folderId)).isZero();
        fake.structuredErrors.put("quiz_filter", new ArrayDeque<>(List.of(new InvalidQuizChoicesException())));

        // when — 마지막 묶음 실패 → 잡 성공
        queue.deliverNext(GenerationQueues.FILTER);

        // then
        mockMvc.perform(get("/api/reviews/jobs/" + jobId).header("Authorization", "Bearer " + accessToken))
                .andExpect(jsonPath("$.status").value("SUCCEEDED"));
        mockMvc.perform(get("/api/quiz-folders").header("Authorization", "Bearer " + accessToken))
                .andExpect(jsonPath("$.folders[0].quizCount").value(1));
        assertThat(completedReports(folderId)).isEqualTo(1);
    }

    @Test
    void 잡이_성공할_때_아직_안_푼_문항이_있으면_회독이_완료되지_않는다() throws Exception {
        // given — 첫 묶음 1문항만 풀고, 마지막 묶음 1문항이 더 붙는다
        String accessToken = login("sub-queue-cycle-open");
        String[] started = startUntilFirstBatchPublished(accessToken, "md-queue-cycle-2");
        String folderId = started[1];
        grade(accessToken, onlyQuizId(accessToken, folderId));

        // when
        queue.deliverNext(GenerationQueues.FILTER);

        // then
        mockMvc.perform(get("/api/quiz-folders").header("Authorization", "Bearer " + accessToken))
                .andExpect(jsonPath("$.folders[0].generating").value(false))
                .andExpect(jsonPath("$.folders[0].quizCount").value(2));
        assertThat(completedReports(folderId)).isZero();
    }

    // 생성 요청부터 첫 묶음 필터까지 흘린다 — 잡은 RUNNING, 폴더엔 첫 묶음 문항이 붙어 있고 마지막 필터 메시지가 남는다
    private String[] startUntilFirstBatchPublished(String accessToken, String contentId) throws Exception {
        String memberId = subjectOf(accessToken);
        String url = "https://test-bucket.s3.us-east-1.amazonaws.com/member/" + memberId + "/" + contentId + ".md";
        s3ContentReader.register(url, TEXT.getBytes(StandardCharsets.UTF_8));
        Content content = contentRepository.save(Content.create(contentId, memberId, "net.md", FileType.MD, 1L, url));
        contentRepository.updateLlmInputTokens(content.getId(), 1_000);
        String response = mockMvc.perform(post("/api/reviews")
                        .header("Authorization", "Bearer " + accessToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"folders\":[{\"fileIds\":[\"" + content.getId() + "\"]}]}"))
                .andExpect(status().isAccepted())
                .andReturn().getResponse().getContentAsString();
        String jobId = JsonPath.read(response, "$.jobs[0].jobId");
        String jobJson = mockMvc.perform(get("/api/reviews/jobs/" + jobId)
                        .header("Authorization", "Bearer " + accessToken))
                .andReturn().getResponse().getContentAsString();
        String folderId = JsonPath.read(jobJson, "$.folderId");
        queue.drain(GenerationQueues.PREPARE_FILE);
        queue.drain(GenerationQueues.CHUNK_INPUT);
        queue.drain(GenerationQueues.CONCEPT);
        queue.drain(GenerationQueues.GENERATE);
        queue.deliverNext(GenerationQueues.FILTER);
        assertThat(queue.pending(GenerationQueues.FILTER)).hasSize(1);
        return new String[] {jobId, folderId};
    }

    private String onlyQuizId(String accessToken, String folderId) throws Exception {
        String json = mockMvc.perform(get("/api/quiz-folders/" + folderId + "/quizzes")
                        .header("Authorization", "Bearer " + accessToken))
                .andExpect(jsonPath("$.quizzes.length()").value(1))
                .andReturn().getResponse().getContentAsString();
        return JsonPath.read(json, "$.quizzes[0].quizId");
    }

    // 회독 풀이(attempt)로 채점 — 구채점(complete)은 완료 판정에 세지 않는다(DEV-649)
    private void grade(String accessToken, String quizId) throws Exception {
        mockMvc.perform(post("/api/reviews/cards/" + quizId + "/attempt")
                        .header("Authorization", "Bearer " + accessToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"grade\":\"GOOD\",\"source\":\"APP\"}"))
                .andExpect(status().isNoContent());
    }

    private int completedReports(String folderId) {
        return jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM folder_report WHERE folder_id = ? AND completed_at IS NOT NULL",
                Integer.class, folderId);
    }

    // DEV-702: PDF 는 창을 자르는 대로 창 행·전사 메시지를 내고, 다 자르면 창 수를 확정하며 청킹 신호를 낸다 — 실제 슬라이서로 끝까지
    @Test
    void PDF_는_창을_자르는_대로_공개하고_다_자르면_창_수를_확정해_끝까지_간다() throws Exception {
        // given — 12쪽 PDF
        String accessToken = login("sub-queue-pdf");
        String memberId = subjectOf(accessToken);
        String url = "https://test-bucket.s3.us-east-1.amazonaws.com/member/" + memberId + "/notes.pdf";
        String[] pages = new String[12];
        for (int i = 0; i < pages.length; i++) {
            pages[i] = "TCP is a connection oriented protocol page " + (i + 1) + ".";
        }
        try (org.apache.pdfbox.pdmodel.PDDocument document = PdfFixtures.documentWithPages(pages);
             java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream()) {
            document.save(out);
            s3ContentReader.register(url, out.toByteArray());
        }
        Content content = contentRepository.save(Content.create("pdf-queue-1", memberId, "notes.pdf", FileType.PDF, 1L,
                url));
        contentRepository.updateLlmInputTokens(content.getId(), 1_000);
        String response = mockMvc.perform(post("/api/reviews")
                        .header("Authorization", "Bearer " + accessToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"folders\":[{\"fileIds\":[\"" + content.getId() + "\"]}]}"))
                .andExpect(status().isAccepted())
                .andReturn().getResponse().getContentAsString();
        String jobId = JsonPath.read(response, "$.jobs[0].jobId");

        // when — 파일 준비
        queue.drain(GenerationQueues.PREPARE_FILE);

        // then — 큐에는 이 퀴즈 생성 작업의 창 하나만 서고(나머지는 꺼낼 때마다 이어 선다), 창 수 확정, 청킹 신호
        Integer windowCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM generation_window WHERE job_id = ?", Integer.class, jobId);
        assertThat(windowCount).isGreaterThan(1);
        assertThat(queue.pending(GenerationQueues.TRANSCRIBE_WINDOW)).hasSize(1);
        assertThat(jdbcTemplate.queryForMap(
                "SELECT status, windows_total FROM generation_chunking WHERE job_id = ?", jobId))
                .containsEntry("status", "TRANSCRIBING").containsEntry("windows_total", windowCount);
        assertThat(queue.pending(GenerationQueues.CHUNK_INPUT)).hasSize(1);

        // 나머지 단계 → 잡 성공
        assertThat(queue.drain(GenerationQueues.TRANSCRIBE_WINDOW)).isEqualTo(windowCount);
        queue.drain(GenerationQueues.CHUNK_INPUT);
        queue.drain(GenerationQueues.CONCEPT);
        queue.drain(GenerationQueues.GENERATE);
        queue.drain(GenerationQueues.FILTER);
        mockMvc.perform(get("/api/reviews/jobs/" + jobId).header("Authorization", "Bearer " + accessToken))
                .andExpect(jsonPath("$.status").value("SUCCEEDED"));
    }
}
