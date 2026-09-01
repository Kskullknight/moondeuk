package kr.moondeuk.api.review.workbench.api;

import kr.moondeuk.api.content.domain.Content;
import kr.moondeuk.api.content.domain.FileType;
import kr.moondeuk.api.content.repository.ContentRepository;
import kr.moondeuk.api.support.AbstractApiIntegrationTest;
import kr.moondeuk.api.support.FakeS3ContentReader;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

// 실 Bedrock·S3 호출 금지 — ApiTestConfig의 FakeLlmClient·fakeEmbeddingClient·FakeS3ContentReader를 쓴다.
// virtualTaskExecutor도 SyncTaskExecutor로 덮여 POST가 돌아오면 실행이 인라인으로 끝나 있다.
class WorkbenchRunApiIntegrationTest extends AbstractApiIntegrationTest {

    @Autowired
    ContentRepository contentRepository;

    @Autowired
    FakeS3ContentReader s3ContentReader;

    @Value("${app.workbench.output-dir}")
    String outputDir;

    private String seedMarkdown(String memberId) {
        String section = "본문 내용 채우기 ".repeat(40);
        String markdown = "# A\n" + section + "\n## B\n" + section + "\n## C\n" + section;
        String url = "https://test-bucket.s3.us-east-1.amazonaws.com/member/" + memberId + "/"
                + UUID.randomUUID() + ".md";
        s3ContentReader.register(url, markdown.getBytes(StandardCharsets.UTF_8));
        Content content = contentRepository.save(Content.create(
                UUID.randomUUID().toString(), memberId, "노트.md", FileType.MD, 42L, url));
        return content.getId();
    }

    private String startRun(String token, String fileId, String pipelinesJson) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/reviews/workbench/runs")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"fileId": "%s", "pipelines": %s, "summaryModelId": "test.summary-model", "generationModelId": "test.generation-model"}
                                """.formatted(fileId, pipelinesJson)))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.runId").isNotEmpty())
                .andReturn();
        return com.jayway.jsonpath.JsonPath.read(result.getResponse().getContentAsString(), "$.runId");
    }

    @Nested
    class 실행 {

        @Test
        void 세_파이프라인을_한_문서로_실행하고_같은_형태의_결과와_지표를_돌려준다() throws Exception {
            // given
            String token = login("sub-workbench-ok");
            String fileId = seedMarkdown(subjectOf(token));

            // when
            String runId = startRun(token, fileId, "[\"baseline\", \"refine\", \"semantic\"]");

            // then — 모든 파이프라인 성공, baseline은 출처가 없어 십분위 null, 파일도 남는다
            mockMvc.perform(get("/api/reviews/workbench/runs/" + runId)
                            .header("Authorization", "Bearer " + token))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.status").value("COMPLETED"))
                    .andExpect(jsonPath("$.chunkCount").value(3))
                    .andExpect(jsonPath("$.pipelines.baseline.status").value("SUCCEEDED"))
                    .andExpect(jsonPath("$.pipelines.refine.status").value("SUCCEEDED"))
                    .andExpect(jsonPath("$.pipelines.baseline.quizzes[0].choices.length()").value(4))
                    .andExpect(jsonPath("$.pipelines.baseline.quizzes[0].provenance").doesNotExist())
                    .andExpect(jsonPath("$.pipelines.baseline.steps[0].modelId").value("test.generation-model"))
                    .andExpect(jsonPath("$.pipelines.refine.meta.boundaries.length()").value(2))
                    .andExpect(jsonPath("$.pipelines.semantic.quizzes[0].provenance.chunkStart").value(0))
                    // 페이크 임베딩은 전부 같은 벡터 → 거리 0. 문서(~1.2k자) < target(10k) → 세그먼트 1개
                    .andExpect(jsonPath("$.pipelines.semantic.status").value("SUCCEEDED"))
                    .andExpect(jsonPath("$.pipelines.semantic.groups.length()").value(1))
                    .andExpect(jsonPath("$.pipelines.semantic.meta.distances.length()").value(2))
                    .andExpect(jsonPath("$.pipelines.semantic.meta.targetChars").value(10000))
                    .andExpect(jsonPath("$.metrics.baseline.positionDeciles").doesNotExist())
                    .andExpect(jsonPath("$.metrics.semantic.positionDeciles.length()").value(10))
                    .andExpect(jsonPath("$.metrics.semantic.estimatedTokens").isNumber())
                    .andExpect(jsonPath("$.finishedAt").isNotEmpty())
                    .andExpect(jsonPath("$.persistError").doesNotExist());
            assertThat(Files.exists(Path.of(outputDir).resolve(runId + ".json"))).isTrue();
        }

        @Test
        void 비용_불러오기는_LangSmith_호출을_파이프라인별로_합산해_돌려준다() throws Exception {
            // given — ApiTestConfig의 fake 출처: baseline 1건(0.0123$), semantic 1건(가격 없음)
            String token = login("sub-workbench-costs");
            String runId = startRun(token, seedMarkdown(subjectOf(token)), "[\"baseline\", \"semantic\"]");

            // when & then
            mockMvc.perform(post("/api/reviews/workbench/runs/" + runId + "/costs")
                            .header("Authorization", "Bearer " + token))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.costs.baseline.llmCalls").value(1))
                    .andExpect(jsonPath("$.costs.baseline.promptTokens").value(1000))
                    .andExpect(jsonPath("$.costs.baseline.costUsd").value(0.0123))
                    .andExpect(jsonPath("$.costs.baseline.costPerQuizUsd").isNumber())
                    .andExpect(jsonPath("$.costs.semantic.costUsd").value(0.0))
                    .andExpect(jsonPath("$.costs.semantic.unpricedModels[0]").value("unpriced-model"));
            // 조회에도 남아 있고 파일에도 갱신된다
            mockMvc.perform(get("/api/reviews/workbench/runs/" + runId).header("Authorization", "Bearer " + token))
                    .andExpect(jsonPath("$.costs.baseline.llmCalls").value(1));
            assertThat(Files.readString(Path.of(outputDir).resolve(runId + ".json"))).contains("\"costUsd\"");
        }
    }

    @Nested
    class 실패 {

        @Test
        void 알_수_없는_파이프라인이면_400() throws Exception {
            String token = login("sub-workbench-bad-pipeline");
            String fileId = seedMarkdown(subjectOf(token));

            mockMvc.perform(post("/api/reviews/workbench/runs")
                            .header("Authorization", "Bearer " + token)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("""
                                    {"fileId": "%s", "pipelines": ["ghost"], "summaryModelId": "m"}
                                    """.formatted(fileId)))
                    .andExpect(status().isBadRequest());
        }

        @Test
        void 없는_파일이면_404() throws Exception {
            String token = login("sub-workbench-no-file");

            mockMvc.perform(post("/api/reviews/workbench/runs")
                            .header("Authorization", "Bearer " + token)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("""
                                    {"fileId": "nope", "pipelines": ["baseline"], "summaryModelId": "m"}
                                    """))
                    .andExpect(status().isNotFound());
        }

        @Test
        void 다른_회원의_실행은_403이고_없는_실행은_404() throws Exception {
            String owner = login("sub-workbench-owner");
            String other = login("sub-workbench-other");
            String runId = startRun(owner, seedMarkdown(subjectOf(owner)), "[\"baseline\"]");

            mockMvc.perform(get("/api/reviews/workbench/runs/" + runId)
                            .header("Authorization", "Bearer " + other))
                    .andExpect(status().isForbidden());
            mockMvc.perform(get("/api/reviews/workbench/runs/ghost")
                            .header("Authorization", "Bearer " + owner))
                    .andExpect(status().isNotFound());
        }
    }
}
