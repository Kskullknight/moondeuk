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
import java.util.ArrayDeque;
import java.util.List;
import java.util.UUID;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;

import com.jayway.jsonpath.JsonPath;

import kr.moondeuk.api.content.domain.Content;
import kr.moondeuk.api.content.domain.FileType;
import kr.moondeuk.api.content.repository.ContentRepository;
import kr.moondeuk.api.support.AbstractApiIntegrationTest;
import kr.moondeuk.api.support.FakeLlmClient;
import kr.moondeuk.api.support.FakeS3ContentReader;

// 단계 파이프라인 API(/api/dev/staged) — 실 S3·LLM·임베딩 호출 금지: S3 는 페이크 등록 바이트, 슬라이스 저장은 FakePdfSliceStore,
// LLM 은 FakeLlmClient(전사는 URL 기본 텍스트, 구조화 응답은 스키마명별 큐), 임베딩은 같은 벡터(거리 0 → 청크 1개).
// 테스트 실행기는 동기라 202 직후 GET 이 완료 상태를 돌려준다.
class StagedPipelineApiIntegrationTest extends AbstractApiIntegrationTest {

    @Autowired
    ContentRepository contentRepository;

    @Autowired
    FakeS3ContentReader s3ContentReader;

    @Autowired
    FakeLlmClient llmClient;

    @BeforeEach
    void resetFake() {
        llmClient.transcripts.clear();
        llmClient.transcribedUrls.clear();
        llmClient.transcribeUserPrompts.clear();
        llmClient.structuredResponses.clear();
        llmClient.structuredPrompts.clear();
    }

    private String seedPdf(String memberId, String... pageTexts) {
        String url = "https://test-bucket.s3.us-east-1.amazonaws.com/member/" + memberId + "/"
                + UUID.randomUUID() + ".pdf";
        s3ContentReader.register(url, pdfBytes(pageTexts));
        Content content = contentRepository.save(Content.create(
                UUID.randomUUID().toString(), memberId, "문서.pdf", FileType.PDF, 42L, url));
        return content.getId();
    }

    private String seedMarkdown(String memberId) {
        String url = "https://test-bucket.s3.us-east-1.amazonaws.com/member/" + memberId + "/"
                + UUID.randomUUID() + ".md";
        s3ContentReader.register(url, "# 제목\n본문".getBytes(StandardCharsets.UTF_8));
        Content content = contentRepository.save(Content.create(
                UUID.randomUUID().toString(), memberId, "노트.md", FileType.MD, 42L, url));
        return content.getId();
    }

    private static byte[] pdfBytes(String... pageTexts) {
        try (PDDocument document = new PDDocument();
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            for (String text : pageTexts) {
                PDPage page = new PDPage();
                document.addPage(page);
                try (PDPageContentStream contentStream = new PDPageContentStream(document, page)) {
                    if (!text.isEmpty()) {
                        contentStream.beginText();
                        contentStream.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA), 12);
                        contentStream.newLineAtOffset(50, 700);
                        contentStream.showText(text);
                        contentStream.endText();
                    }
                }
            }
            document.save(out);
            return out.toByteArray();
        } catch (IOException e) {
            throw new UncheckedIOException("테스트 PDF 생성 실패", e);
        }
    }

    private static String[] pages(int count) {
        String[] texts = new String[count];
        for (int i = 0; i < count; i++) {
            texts[i] = "page " + (i + 1);
        }
        return texts;
    }

    private void stubStages() {
        llmClient.structuredResponses.put("concepts", new ArrayDeque<>(List.of("""
                {"learningGoal":"목표","concepts":["TCP: 연결형 프로토콜"]}
                """)));
        llmClient.structuredResponses.put("quizzes_with_evidence", new ArrayDeque<>(List.of("""
                {"quizzes":[
                  {"conceptIndex":1,"question":"TCP 의 특징은?","answer":"연결형","choices":["연결형","비연결형","무상태","브로드캐스트"],"negative":false,"evidence":"TCP 는 연결형 프로토콜이다."},
                  {"conceptIndex":1,"question":"TCP 의 다른 특징은?","answer":"신뢰성","choices":["신뢰성","비연결형","무상태","브로드캐스트"],"negative":false}
                ]}
                """)));
        llmClient.structuredResponses.put("quiz_filter", new ArrayDeque<>(List.of("""
                {"verdicts":[{"quiz":1,"keep":true,"reason":"ok"},{"quiz":2,"keep":false,"reason":"자료에 없음"}]}
                """)));
    }

    @Nested
    class 기본값 {

        @Test
        void defaults_는_프롬프트_원문과_자리표시자_옵션_모델_기본값을_준다() throws Exception {
            // given
            String token = login("sub-staged-defaults");

            // when & then
            mockMvc.perform(get("/api/dev/staged/defaults").header("Authorization", "Bearer " + token))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.prompts.transcribeUser").value(org.hamcrest.Matchers.containsString("{n}")))
                    .andExpect(jsonPath("$.prompts.generateSystem").isNotEmpty())
                    .andExpect(jsonPath("$.prompts.filterUser").value(org.hamcrest.Matchers.containsString("{quizzes}")))
                    .andExpect(jsonPath("$.placeholders.filterUser[2]").value("quizzes"))
                    .andExpect(jsonPath("$.placeholders.transcribeSystem.length()").value(0))
                    .andExpect(jsonPath("$.prompts.conceptSystem").value(org.hamcrest.Matchers.containsString("JSON")))
                    .andExpect(jsonPath("$.prompts.filterSystem").value(org.hamcrest.Matchers.containsString("JSON")))
                    .andExpect(jsonPath("$.placeholders.filterSystem.length()").value(0))
                    .andExpect(jsonPath("$.options.pagesPerWindow").value(5))
                    .andExpect(jsonPath("$.options.overlapPages").value(0))
                    .andExpect(jsonPath("$.options.chunk.percentile").value(99.0))
                    .andExpect(jsonPath("$.options.chunk.maxChars").value(5000))
                    .andExpect(jsonPath("$.options.chunk.minChars").value(500))
                    .andExpect(jsonPath("$.options.maxConceptsPerChunk").value(org.hamcrest.Matchers.nullValue()))
                    .andExpect(jsonPath("$.options.quizzesPerConcept").value(3))
                    .andExpect(jsonPath("$.options.keepPerConcept").value(1))
                    .andExpect(jsonPath("$.models.transcribe").value("test.staged-model"))
                    .andExpect(jsonPath("$.models.filter").isNotEmpty());
        }

        @Test
        void 무토큰은_401() throws Exception {
            // when & then
            mockMvc.perform(get("/api/dev/staged/defaults")).andExpect(status().isUnauthorized());
        }
    }

    @Nested
    class 실행 {

        @Test
        void PDF_실행은_202_후_조회에서_단계별_결과와_통과_문항을_돌려준다() throws Exception {
            // given — 9쪽 PDF, 창 5·겹침 1 → 1-5 / 5-9. 전사는 페이크 기본 텍스트, 청킹은 거리 0 → 청크 1개
            String token = login("sub-staged-run");
            String fileId = seedPdf(subjectOf(token), pages(9));
            stubStages();

            // when
            String body = mockMvc.perform(post("/api/dev/staged/runs")
                            .header("Authorization", "Bearer " + token)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("""
                                    {"fileId": "%s", "label": "실험 1",
                                     "options": {"pagesPerWindow": 5, "overlapPages": 1, "minFragmentChars": 1, "keepPerConcept": 1},
                                     "models": {"generate": "custom.generate-model"},
                                     "prompts": {"transcribeUser": "페이지 {n}장"}}
                                    """.formatted(fileId)))
                    .andExpect(status().isAccepted())
                    .andExpect(jsonPath("$.runId").isNotEmpty())
                    .andExpect(jsonPath("$.status").isNotEmpty())
                    .andReturn().getResponse().getContentAsString();
            String runId = JsonPath.read(body, "$.runId");

            // then — 동기 실행기라 즉시 완료
            mockMvc.perform(get("/api/dev/staged/runs/" + runId).header("Authorization", "Bearer " + token))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.runId").value(runId))
                    .andExpect(jsonPath("$.label").value("실험 1"))
                    .andExpect(jsonPath("$.status").value("COMPLETED"))
                    .andExpect(jsonPath("$.error").doesNotExist())
                    .andExpect(jsonPath("$.transcription.windows.length()").value(2))
                    .andExpect(jsonPath("$.transcription.windows[0].pageStart").value(1))
                    .andExpect(jsonPath("$.transcription.windows[0].pageEnd").value(5))
                    .andExpect(jsonPath("$.transcription.windows[1].pageStart").value(5))
                    .andExpect(jsonPath("$.transcription.windows[1].pageEnd").value(9))
                    .andExpect(jsonPath("$.transcription.text").isNotEmpty())
                    .andExpect(jsonPath("$.transcription.calls.length()").value(2))
                    .andExpect(jsonPath("$.chunking.sentenceCount").isNumber())
                    .andExpect(jsonPath("$.chunking.chunks.length()").value(1))
                    .andExpect(jsonPath("$.chunks.length()").value(1))
                    .andExpect(jsonPath("$.chunks[0].status").value("COMPLETED"))
                    .andExpect(jsonPath("$.chunks[0].learningGoal").value("목표"))
                    .andExpect(jsonPath("$.chunks[0].concepts[0].name").value("TCP"))
                    .andExpect(jsonPath("$.chunks[0].generated.length()").value(2))
                    // 문항 1 은 필터 통과지만 가짜 전사본에 없는 근거라 미매칭(DEV-652), 문항 2 는 필터 탈락 — 통과 문항이 없어 점수 상위 채움으로
                    // 문항 2 가 보충 유지된다(2026-10-27 결정: 개념을 비우지 않는다)
                    .andExpect(jsonPath("$.chunks[0].generated[0].evidence").value("TCP 는 연결형 프로토콜이다."))
                    .andExpect(jsonPath("$.chunks[0].generated[0].evidenceMatched").value(false))
                    // 못 찾은 근거의 쪽수는 청크 전체 — 전사 창 시작 페이지 기준(겹침 창은 첫 장 제외)
                    .andExpect(jsonPath("$.chunks[0].generated[0].pages[0]").value(1))
                    .andExpect(jsonPath("$.chunks[0].generated[0].pages[1]").value(6))
                    .andExpect(jsonPath("$.chunks[0].verdicts[0].keep").value(false))
                    .andExpect(jsonPath("$.chunks[0].verdicts[0].unmatched").value(true))
                    .andExpect(jsonPath("$.chunks[0].verdicts[0].overflow").value(false))
                    .andExpect(jsonPath("$.chunks[0].verdicts[1].keep").value(true))
                    .andExpect(jsonPath("$.chunks[0].verdicts[1].unmatched").value(false))
                    .andExpect(jsonPath("$.chunks[0].calls.length()").value(3))
                    .andExpect(jsonPath("$.chunks[0].calls[1].modelId").value("custom.generate-model"))
                    .andExpect(jsonPath("$.quizzes.length()").value(1))
                    .andExpect(jsonPath("$.transcription.text").value(org.hamcrest.Matchers.startsWith("<<<PAGE 1>>>")))
                    .andExpect(jsonPath("$.summary.chunks").value(1))
                    .andExpect(jsonPath("$.summary.kept").value(1))
                    .andExpect(jsonPath("$.summary.removed").value(1))
                    .andExpect(jsonPath("$.summary.unmatched").value(1))
                    .andExpect(jsonPath("$.settings.options.pagesPerWindow").value(5))
                    .andExpect(jsonPath("$.settings.options.chunk.minFragmentChars").value(1))
                    .andExpect(jsonPath("$.settings.options.keepPerConcept").value(1))
                    .andExpect(jsonPath("$.settings.models.transcribe").value("test.staged-model"))
                    .andExpect(jsonPath("$.settings.models.generate").value("custom.generate-model"))
                    .andExpect(jsonPath("$.settings.prompts.transcribeUser").value("페이지 {n}장"))
                    .andExpect(jsonPath("$.settings.prompts.conceptUser").value(org.hamcrest.Matchers.containsString("{document}")))
                    .andExpect(jsonPath("$.createdAt").isNotEmpty())
                    .andExpect(jsonPath("$.finishedAt").isNotEmpty());
            assertThat(llmClient.transcribeUserPrompts).containsExactly("페이지 5장", "페이지 4장");
        }

        @Test
        void md_파일은_400() throws Exception {
            // given
            String token = login("sub-staged-md");
            String fileId = seedMarkdown(subjectOf(token));

            // when & then
            mockMvc.perform(post("/api/dev/staged/runs")
                            .header("Authorization", "Bearer " + token)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"fileId\": \"" + fileId + "\"}"))
                    .andExpect(status().isBadRequest());
        }

        @Test
        void 겹침_2는_400() throws Exception {
            // given
            String token = login("sub-staged-overlap");
            String fileId = seedPdf(subjectOf(token), pages(2));

            // when & then
            mockMvc.perform(post("/api/dev/staged/runs")
                            .header("Authorization", "Bearer " + token)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"fileId\": \"" + fileId + "\", \"options\": {\"pagesPerWindow\": 5, \"overlapPages\": 2}}"))
                    .andExpect(status().isBadRequest());
        }

        @Test
        void 남의_pdf_는_403() throws Exception {
            // given
            String owner = login("sub-staged-owner");
            String fileId = seedPdf(subjectOf(owner), pages(2));
            String intruder = login("sub-staged-intruder");

            // when & then
            mockMvc.perform(post("/api/dev/staged/runs")
                            .header("Authorization", "Bearer " + intruder)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"fileId\": \"" + fileId + "\"}"))
                    .andExpect(status().isForbidden());
        }

        @Test
        void 없는_파일은_404() throws Exception {
            // given
            String token = login("sub-staged-nofile");

            // when & then
            mockMvc.perform(post("/api/dev/staged/runs")
                            .header("Authorization", "Bearer " + token)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"fileId\": \"no-such-file\"}"))
                    .andExpect(status().isNotFound());
        }

        @Test
        void 없는_실행_조회는_404() throws Exception {
            // given
            String token = login("sub-staged-norun");

            // when & then
            mockMvc.perform(get("/api/dev/staged/runs/no-such-run").header("Authorization", "Bearer " + token))
                    .andExpect(status().isNotFound());
        }

        @Test
        void 남의_실행_조회는_403() throws Exception {
            // given
            String owner = login("sub-staged-run-owner");
            String fileId = seedPdf(subjectOf(owner), pages(2));
            stubStages();
            String body = mockMvc.perform(post("/api/dev/staged/runs")
                            .header("Authorization", "Bearer " + owner)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"fileId\": \"" + fileId + "\", \"options\": {\"minFragmentChars\": 1}}"))
                    .andExpect(status().isAccepted())
                    .andReturn().getResponse().getContentAsString();
            String runId = JsonPath.read(body, "$.runId");
            String intruder = login("sub-staged-run-intruder");

            // when & then
            mockMvc.perform(get("/api/dev/staged/runs/" + runId).header("Authorization", "Bearer " + intruder))
                    .andExpect(status().isForbidden());
        }
    }
}
