package kr.moondeuk.api.review.workbench.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;

import com.jayway.jsonpath.JsonPath;

import kr.moondeuk.api.content.domain.Content;
import kr.moondeuk.api.content.domain.FileType;
import kr.moondeuk.api.content.repository.ContentRepository;
import kr.moondeuk.api.review.generation.infrastructure.ai.DecisionClient.ChoiceDecision;
import kr.moondeuk.api.review.generation.infrastructure.ai.DecisionClient.ImagePart;
import kr.moondeuk.api.review.generation.infrastructure.ai.DecisionClient.Probability;
import kr.moondeuk.api.review.generation.infrastructure.ai.DecisionClient.TextPart;
import kr.moondeuk.api.review.workbench.domain.rotation.RotationRun;
import kr.moondeuk.api.review.workbench.infrastructure.RotationRunFileStore;
import kr.moondeuk.api.support.AbstractApiIntegrationTest;
import kr.moondeuk.api.support.FakeDecisionClient;
import kr.moondeuk.api.support.FakeS3ContentReader;

// 회전 판정 API(/api/dev/rotation) — 실 S3·Decisions 호출 금지: S3 는 페이크 등록 바이트, 판정은 FakeDecisionClient
// (큐가 비면 첫 선택지 "0"/"A" 를 고른다). 테스트 실행기는 동기라 202 직후 GET 이 완료 상태를 돌려준다.
class RotationWorkbenchApiIntegrationTest extends AbstractApiIntegrationTest {

    @Autowired
    ContentRepository contentRepository;

    @Autowired
    FakeS3ContentReader s3ContentReader;

    @Autowired
    FakeDecisionClient decisionClient;

    @Autowired
    RotationRunFileStore fileStore;

    @BeforeEach
    void resetFake() {
        decisionClient.reset();
    }

    private String seed(String memberId, FileType type, byte[] bytes) {
        String url = "https://test-bucket.s3.us-east-1.amazonaws.com/member/" + memberId + "/" + UUID.randomUUID();
        s3ContentReader.register(url, bytes);
        Content content = contentRepository.save(Content.create(
                UUID.randomUUID().toString(), memberId, "문서", type, 42L, url));
        return content.getId();
    }

    private static byte[] pdf(int pages) {
        try (PDDocument document = new PDDocument(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            for (int i = 0; i < pages; i++) {
                PDPage page = new PDPage(new PDRectangle(200, 300));
                document.addPage(page);
                try (PDPageContentStream content = new PDPageContentStream(document, page)) {
                    content.addRect(10, 250, 80, 40);
                    content.fill();
                }
            }
            document.save(out);
            return out.toByteArray();
        } catch (IOException e) {
            throw new UncheckedIOException("테스트 PDF 생성 실패", e);
        }
    }

    private String start(String token, String body) throws Exception {
        String response = mockMvc.perform(post("/api/dev/rotation/runs")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.runId").isNotEmpty())
                .andReturn().getResponse().getContentAsString();
        return JsonPath.read(response, "$.runId");
    }

    @Nested
    class 기본값 {

        @Test
        void defaults_는_옵션_문구_모델_쪽수_상한을_준다() throws Exception {
            String token = login("sub-rotation-defaults");

            mockMvc.perform(get("/api/dev/rotation/defaults").header("Authorization", "Bearer " + token))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.options.pageFrom").value(1))
                    .andExpect(jsonPath("$.options.pageTo").value(10))
                    .andExpect(jsonPath("$.options.baseRotation").value(0))
                    .andExpect(jsonPath("$.options.longEdgePx").value(1024))
                    .andExpect(jsonPath("$.options.detail").value("high"))
                    .andExpect(jsonPath("$.options.methods.length()").value(2))
                    .andExpect(jsonPath("$.prompts.absoluteInstructions").isNotEmpty())
                    .andExpect(jsonPath("$.prompts.comparePrompt").isNotEmpty())
                    .andExpect(jsonPath("$.model").value("openai:gpt-6-luna"))
                    .andExpect(jsonPath("$.maxPages").value(40));
        }

        @Test
        void 무토큰은_401() throws Exception {
            mockMvc.perform(get("/api/dev/rotation/defaults")).andExpect(status().isUnauthorized());
        }
    }

    @Nested
    class 실행 {

        @Test
        void 두_방식_모두_쪽마다_4회씩_판정하고_요약을_돌려준다() throws Exception {
            // given — 2쪽 PDF, 원본 보정각 0. 첫 호출(1쪽 절대 판정 variant 0 = 원본 그대로)만 정답 "0" 을 확률 0.9 로 고르고
            // 나머지는 페이크 기본("0"/"A" 확률 0.8)
            String token = login("sub-rotation-run");
            String fileId = seed(subjectOf(token), FileType.PDF, pdf(2));

            // when
            String runId = start(token, """
                    {"fileId": "%s", "label": "회전 1", "model": "openai:gpt-6-luna",
                     "options": {"pageFrom": 1, "pageTo": 5, "longEdgePx": 256, "detail": "low"},
                     "prompts": {"comparePrompt": "네 장 중 바로 선 것"}}
                    """.formatted(fileId));

            // then
            String body = mockMvc.perform(get("/api/dev/rotation/runs/" + runId)
                            .header("Authorization", "Bearer " + token))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.status").value("COMPLETED"))
                    .andExpect(jsonPath("$.label").value("회전 1"))
                    .andExpect(jsonPath("$.pageCount").value(2))
                    .andExpect(jsonPath("$.pages.length()").value(2))
                    .andExpect(jsonPath("$.pages[0].height").value(256))
                    .andExpect(jsonPath("$.pages[0].preview").value(org.hamcrest.Matchers.startsWith("data:image/jpeg;base64,")))
                    .andExpect(jsonPath("$.plannedTrials").value(16))
                    .andExpect(jsonPath("$.doneTrials").value(16))
                    .andExpect(jsonPath("$.settings.prompts.comparePrompt").value("네 장 중 바로 선 것"))
                    .andExpect(jsonPath("$.settings.prompts.absolutePrompt").isNotEmpty())
                    .andExpect(jsonPath("$.summary.length()").value(2))
                    .andReturn().getResponse().getContentAsString();

            // 절대 판정: 페이크는 늘 "0" — 쪽마다 variant 0 만 정답(1/4)
            assertThat((Integer) JsonPath.read(body, "$.summary[0].correct")).isEqualTo(2);
            assertThat((Integer) JsonPath.read(body, "$.summary[0].answered")).isEqualTo(8);
            assertThat((Integer) JsonPath.read(body, "$.summary[0].confusion['270']['0']")).isEqualTo(2);
            // 비교: 페이크는 늘 "A" — 정답 칸이 A 인 variant 0 만 정답
            assertThat((String) JsonPath.read(body, "$.summary[1].method")).isEqualTo("COMPARE");
            assertThat((Integer) JsonPath.read(body, "$.summary[1].correct")).isEqualTo(2);
            List<Integer> cells = JsonPath.read(body, "$.trials[?(@.method=='COMPARE' && @.page==1 && @.variant==1)].cellRotations[*]");
            assertThat(cells).containsExactly(270, 0, 90, 180);

            // 요청 모양 — 절대 판정은 [문구, 이미지], 비교는 [문구, 라벨, 이미지 ×4]
            assertThat(decisionClient.calls).hasSize(16);
            FakeDecisionClient.Call absolute = decisionClient.calls.stream()
                    .filter(c -> c.input().size() == 2).findFirst().orElseThrow();
            assertThat(absolute.modelId()).isEqualTo("openai:gpt-6-luna");
            assertThat(absolute.imageDetail()).isEqualTo("low");
            assertThat(absolute.input().get(1)).isInstanceOf(ImagePart.class);
            assertThat(absolute.question().choices()).extracting(c -> c.value())
                    .containsExactly("0", "90", "180", "270", "unreadable");
            FakeDecisionClient.Call compare = decisionClient.calls.stream()
                    .filter(c -> c.input().size() == 9).findFirst().orElseThrow();
            assertThat(((TextPart) compare.input().get(0)).text()).isEqualTo("네 장 중 바로 선 것");
            assertThat(((TextPart) compare.input().get(1)).text()).isEqualTo("Image A:");

            // 파일에도 남고 되읽으면 같은 시험 수
            RotationRun saved = fileStore.load(runId).orElseThrow();
            assertThat(saved.trials()).hasSize(16);
            assertThat(saved.settings().options().detail()).isEqualTo("low");
        }

        @Test
        void 원본_보정각과_방식을_고르면_그_방식만_정답을_보정각_기준으로_만든다() throws Exception {
            // given — 원본이 누워 있어 시계 90 을 돌려야 바로 선다고 가정
            String token = login("sub-rotation-base");
            String fileId = seed(subjectOf(token), FileType.PDF, pdf(1));
            decisionClient.decisions.add(new ChoiceDecision("90",
                    List.of(new Probability("90", 0.9), new Probability("0", 0.1)), 0.8, null, 300, 10));

            // when
            String runId = start(token, """
                    {"fileId": "%s", "options": {"baseRotation": 90, "methods": ["ABSOLUTE"], "longEdgePx": 200}}
                    """.formatted(fileId));

            // then — variant 0(원본 그대로)의 정답은 "90"
            mockMvc.perform(get("/api/dev/rotation/runs/" + runId).header("Authorization", "Bearer " + token))
                    .andExpect(jsonPath("$.status").value("COMPLETED"))
                    .andExpect(jsonPath("$.plannedTrials").value(4))
                    .andExpect(jsonPath("$.summary.length()").value(1))
                    .andExpect(jsonPath("$.trials[0].expected").value("90"))
                    .andExpect(jsonPath("$.trials[0].choice").value("90"))
                    .andExpect(jsonPath("$.trials[0].correct").value(true))
                    .andExpect(jsonPath("$.trials[0].inputTokens").value(300))
                    .andExpect(jsonPath("$.trials[1].expected").value("0"));
        }

        @Test
        void 판정_호출_실패는_그_시험만_error_로_남긴다() throws Exception {
            String token = login("sub-rotation-error");
            String fileId = seed(subjectOf(token), FileType.PDF, pdf(1));
            decisionClient.failNext = 1;

            String runId = start(token, """
                    {"fileId": "%s", "options": {"methods": ["ABSOLUTE"], "longEdgePx": 200}}
                    """.formatted(fileId));

            mockMvc.perform(get("/api/dev/rotation/runs/" + runId).header("Authorization", "Bearer " + token))
                    .andExpect(jsonPath("$.status").value("COMPLETED"))
                    .andExpect(jsonPath("$.doneTrials").value(4))
                    .andExpect(jsonPath("$.summary[0].errors").value(1))
                    .andExpect(jsonPath("$.summary[0].answered").value(3));
        }

        @Test
        void 시작_쪽이_문서를_넘으면_실행이_FAILED() throws Exception {
            String token = login("sub-rotation-range");
            String fileId = seed(subjectOf(token), FileType.PDF, pdf(2));

            String runId = start(token, """
                    {"fileId": "%s", "options": {"pageFrom": 3, "pageTo": 4}}
                    """.formatted(fileId));

            mockMvc.perform(get("/api/dev/rotation/runs/" + runId).header("Authorization", "Bearer " + token))
                    .andExpect(jsonPath("$.status").value("FAILED"))
                    .andExpect(jsonPath("$.error").value(org.hamcrest.Matchers.containsString("문서 쪽수 2")));
        }
    }

    @Nested
    class 자동_보정 {

        @Test
        void 문턱_이상인_쪽만_돌린_보정_PDF_와_쪽_이미지_원본을_내려준다() throws Exception {
            // given — 3쪽. 원본 칸은 page % 4: 1쪽 B·2쪽 C·3쪽 D 가 0°, 그 다음 칸이 +90°씩.
            // 1쪽 C(=시계 90) 0.9 → 적용, 2쪽 A(=180) 0.5 → 문턱 0.7 미달로 그대로, 3쪽 D(=0) → 이미 정방향
            String token = login("sub-rotation-correct");
            byte[] original = pdf(3);
            String fileId = seed(subjectOf(token), FileType.PDF, original);
            decisionClient.decisions.add(decision("C", 0.9));
            decisionClient.decisions.add(decision("A", 0.5));
            decisionClient.decisions.add(decision("D", 0.95));

            // when
            String runId = start(token, """
                    {"fileId": "%s", "options": {"mode": "CORRECT", "longEdgePx": 200}}
                    """.formatted(fileId));

            // then
            mockMvc.perform(get("/api/dev/rotation/runs/" + runId).header("Authorization", "Bearer " + token))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.status").value("COMPLETED"))
                    .andExpect(jsonPath("$.settings.options.mode").value("CORRECT"))
                    .andExpect(jsonPath("$.settings.options.threshold").value(0.7))
                    .andExpect(jsonPath("$.plannedTrials").value(3))
                    .andExpect(jsonPath("$.doneTrials").value(3))
                    .andExpect(jsonPath("$.trials.length()").value(0))
                    .andExpect(jsonPath("$.summary.length()").value(0))
                    .andExpect(jsonPath("$.corrections[0].angle").value(90))
                    .andExpect(jsonPath("$.corrections[0].applied").value(true))
                    .andExpect(jsonPath("$.corrections[0].pdfRotate").value(90))
                    .andExpect(jsonPath("$.corrections[1].angle").value(180))
                    .andExpect(jsonPath("$.corrections[1].applied").value(false))
                    .andExpect(jsonPath("$.corrections[2].angle").value(0))
                    .andExpect(jsonPath("$.correctionSummary.rotated").value(1))
                    .andExpect(jsonPath("$.correctionSummary.belowThreshold").value(1))
                    .andExpect(jsonPath("$.correctionSummary.upright").value(1));

            // 4방향 비교 입력 — 문구 + (라벨, 이미지) × 4
            assertThat(decisionClient.calls).hasSize(3);
            assertThat(decisionClient.calls.get(0).input()).hasSize(9);

            byte[] corrected = mockMvc.perform(get("/api/dev/rotation/runs/" + runId + "/corrected")
                            .header("Authorization", "Bearer " + token))
                    .andExpect(status().isOk())
                    .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.content()
                            .contentType(MediaType.APPLICATION_PDF))
                    .andReturn().getResponse().getContentAsByteArray();
            try (PDDocument document = org.apache.pdfbox.Loader.loadPDF(corrected)) {
                assertThat(document.getPage(0).getRotation()).isEqualTo(90);
                assertThat(document.getPage(1).getRotation()).isZero();
                assertThat(document.getPage(2).getRotation()).isZero();
            }

            byte[] originalBack = mockMvc.perform(get("/api/dev/rotation/runs/" + runId + "/original")
                            .header("Authorization", "Bearer " + token))
                    .andExpect(status().isOk())
                    .andReturn().getResponse().getContentAsByteArray();
            assertThat(originalBack).isEqualTo(original);

            mockMvc.perform(get("/api/dev/rotation/runs/" + runId + "/pages/2").header("Authorization", "Bearer " + token))
                    .andExpect(status().isOk())
                    .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.content()
                            .contentType(MediaType.IMAGE_JPEG));
            mockMvc.perform(get("/api/dev/rotation/runs/" + runId + "/pages/9").header("Authorization", "Bearer " + token))
                    .andExpect(status().isNotFound());
        }

        @Test
        void 측정_실행에는_보정_PDF_가_없고_남의_실행_파일은_403() throws Exception {
            String owner = login("sub-rotation-correct-owner");
            String other = login("sub-rotation-correct-other");
            String fileId = seed(subjectOf(owner), FileType.PDF, pdf(1));
            String runId = start(owner, """
                    {"fileId": "%s", "options": {"methods": ["ABSOLUTE"], "longEdgePx": 200}}
                    """.formatted(fileId));

            mockMvc.perform(get("/api/dev/rotation/runs/" + runId + "/corrected").header("Authorization", "Bearer " + owner))
                    .andExpect(status().isNotFound());
            mockMvc.perform(get("/api/dev/rotation/runs/" + runId + "/pages/1").header("Authorization", "Bearer " + owner))
                    .andExpect(status().isOk());
            mockMvc.perform(get("/api/dev/rotation/runs/" + runId + "/original").header("Authorization", "Bearer " + other))
                    .andExpect(status().isForbidden());
            mockMvc.perform(get("/api/dev/rotation/runs/" + runId + "/pages/1").header("Authorization", "Bearer " + other))
                    .andExpect(status().isForbidden());
        }

        @Test
        void 문턱이_범위를_벗어나면_400() throws Exception {
            String token = login("sub-rotation-threshold");
            String fileId = seed(subjectOf(token), FileType.PDF, pdf(1));

            mockMvc.perform(post("/api/dev/rotation/runs")
                            .header("Authorization", "Bearer " + token)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"fileId\": \"%s\", \"options\": {\"mode\": \"CORRECT\", \"threshold\": 1.5}}"
                                    .formatted(fileId)))
                    .andExpect(status().isBadRequest());
        }

        private static ChoiceDecision decision(String choice, double probability) {
            return new ChoiceDecision(choice, List.of(new Probability(choice, probability)), probability, null, 3000, 10);
        }
    }

    @Nested
    class 검증 {

        @Test
        void 옵션_범위_오류와_지원_외_형식은_400() throws Exception {
            String token = login("sub-rotation-400");
            String pdfId = seed(subjectOf(token), FileType.PDF, pdf(1));
            String mdId = seed(subjectOf(token), FileType.MD, "# 제목".getBytes(StandardCharsets.UTF_8));

            for (String body : List.of(
                    "{\"fileId\": \"%s\", \"options\": {\"baseRotation\": 45}}".formatted(pdfId),
                    "{\"fileId\": \"%s\", \"options\": {\"pageFrom\": 1, \"pageTo\": 41}}".formatted(pdfId),
                    "{\"fileId\": \"%s\", \"options\": {\"detail\": \"ultra\"}}".formatted(pdfId),
                    "{\"fileId\": \"%s\"}".formatted(mdId),
                    "{}")) {
                mockMvc.perform(post("/api/dev/rotation/runs")
                                .header("Authorization", "Bearer " + token)
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(body))
                        .andExpect(status().isBadRequest());
            }
        }

        @Test
        void 남의_파일은_403_없는_파일은_404_남의_실행은_403_없는_실행은_404() throws Exception {
            String owner = login("sub-rotation-owner");
            String other = login("sub-rotation-other");
            String fileId = seed(subjectOf(owner), FileType.PDF, pdf(1));

            mockMvc.perform(post("/api/dev/rotation/runs").header("Authorization", "Bearer " + other)
                            .contentType(MediaType.APPLICATION_JSON).content("{\"fileId\": \"%s\"}".formatted(fileId)))
                    .andExpect(status().isForbidden());
            mockMvc.perform(post("/api/dev/rotation/runs").header("Authorization", "Bearer " + other)
                            .contentType(MediaType.APPLICATION_JSON).content("{\"fileId\": \"nope\"}"))
                    .andExpect(status().isNotFound());

            String runId = start(owner, """
                    {"fileId": "%s", "options": {"methods": ["ABSOLUTE"], "longEdgePx": 200}}
                    """.formatted(fileId));
            mockMvc.perform(get("/api/dev/rotation/runs/" + runId).header("Authorization", "Bearer " + other))
                    .andExpect(status().isForbidden());
            mockMvc.perform(get("/api/dev/rotation/runs/missing-run").header("Authorization", "Bearer " + owner))
                    .andExpect(status().isNotFound());
        }
    }
}
