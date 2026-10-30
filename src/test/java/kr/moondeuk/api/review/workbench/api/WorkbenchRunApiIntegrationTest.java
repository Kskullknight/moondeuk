package kr.moondeuk.api.review.workbench.api;

import kr.moondeuk.api.content.domain.Content;
import kr.moondeuk.api.content.domain.FileType;
import kr.moondeuk.api.content.repository.ContentRepository;
import kr.moondeuk.api.support.AbstractApiIntegrationTest;
import kr.moondeuk.api.support.FakeS3ContentReader;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

// 실 Bedrock·S3 호출 금지 — ApiTestConfig의 FakeLlmClient·fakeEmbeddingClient·FakeS3ContentReader를 쓴다.
// virtualTaskExecutor도 SyncTaskExecutor로 덮여 POST가 돌아오면 실행이 인라인으로 끝나 있다.
class WorkbenchRunApiIntegrationTest extends AbstractApiIntegrationTest {

    @Autowired
    ContentRepository contentRepository;

    @Autowired
    FakeS3ContentReader s3ContentReader;

    @Autowired
    kr.moondeuk.api.support.FakeLlmClient llmClient;

    // 응답 파싱용 — 테스트 컨텍스트에 Jackson 2 ObjectMapper 빈이 없어 직접 만든다
    private final com.fasterxml.jackson.databind.ObjectMapper objectMapper = new com.fasterxml.jackson.databind.ObjectMapper();

    @Value("${app.workbench.output-dir}")
    String outputDir;

    // FakeLlmClient 는 컨텍스트 공유 싱글턴 — 다른 테스트 클래스가 남긴 상태(commands·error·구조화 응답)를 지운다
    @BeforeEach
    void resetLlmFake() {
        llmClient.commands = new kr.moondeuk.api.support.FakeLlmClient().commands;
        llmClient.failNext = false;
        llmClient.error = null;
        llmClient.structuredResponses.clear();
        llmClient.structuredErrors.clear();
    }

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
        MvcResult result = mockMvc.perform(post("/api/dev/workbench/runs")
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
        void 두_파이프라인을_한_문서로_실행하고_같은_형태의_결과와_지표를_돌려준다() throws Exception {
            // given
            String token = login("sub-workbench-ok");
            String fileId = seedMarkdown(subjectOf(token));

            // when
            String runId = startRun(token, fileId, "[\"baseline\", \"semantic\"]");

            // then — 모든 파이프라인 성공, baseline은 출처가 없어 십분위 null, 파일도 남는다
            mockMvc.perform(get("/api/dev/workbench/runs/" + runId)
                            .header("Authorization", "Bearer " + token))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.status").value("COMPLETED"))
                    .andExpect(jsonPath("$.chunkCount").value(3))
                    .andExpect(jsonPath("$.pipelines.baseline.status").value("SUCCEEDED"))
                    // 예산을 안 주면 운영 기본 예산(테스트 설정 20)을 쓴다
                    .andExpect(jsonPath("$.pipelines.baseline.meta.budget").value(20))
                    .andExpect(jsonPath("$.pipelines.baseline.quizzes[0].choices.length()").value(4))
                    .andExpect(jsonPath("$.pipelines.baseline.quizzes[0].provenance").doesNotExist())
                    .andExpect(jsonPath("$.pipelines.baseline.steps[0].modelId").value("test.generation-model"))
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
            mockMvc.perform(post("/api/dev/workbench/runs/" + runId + "/costs")
                            .header("Authorization", "Bearer " + token))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.costs.baseline.llmCalls").value(1))
                    .andExpect(jsonPath("$.costs.baseline.promptTokens").value(1000))
                    .andExpect(jsonPath("$.costs.baseline.costUsd").value(0.0123))
                    .andExpect(jsonPath("$.costs.baseline.costPerQuizUsd").isNumber())
                    .andExpect(jsonPath("$.costs.semantic.costUsd").value(0.0))
                    .andExpect(jsonPath("$.costs.semantic.unpricedModels[0]").value("unpriced-model"));
            // 조회에도 남아 있고 파일에도 갱신된다
            mockMvc.perform(get("/api/dev/workbench/runs/" + runId).header("Authorization", "Bearer " + token))
                    .andExpect(jsonPath("$.costs.baseline.llmCalls").value(1));
            assertThat(Files.readString(Path.of(outputDir).resolve(runId + ".json"))).contains("\"costUsd\"");
        }

        @Test
        void 클러스터_파이프라인은_흩어진_출처와_개념_메타를_낸다() throws Exception {
            // given — 청크 3개, 개념 3개(FakeLlmClient 기본) → k = min(3, 25, 3−1) = 2. 임베딩이 전부 같아 {0,1},{2}
            String token = login("sub-workbench-cluster");
            String fileId = seedMarkdown(subjectOf(token));

            // when
            String runId = startRun(token, fileId, "[\"cluster\"]");

            // then
            mockMvc.perform(get("/api/dev/workbench/runs/" + runId).header("Authorization", "Bearer " + token))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.status").value("COMPLETED"))
                    .andExpect(jsonPath("$.pipelines.cluster.status").value("SUCCEEDED"))
                    .andExpect(jsonPath("$.pipelines.cluster.groups.length()").value(2))
                    .andExpect(jsonPath("$.pipelines.cluster.groups[0].chunks[0]").value(0))
                    .andExpect(jsonPath("$.pipelines.cluster.groups[0].chunks[1]").value(1))
                    .andExpect(jsonPath("$.pipelines.cluster.groups[1].chunks[0]").value(2))
                    .andExpect(jsonPath("$.pipelines.cluster.quizzes.length()").value(2))
                    .andExpect(jsonPath("$.pipelines.cluster.quizzes[0].provenance.chunks.length()").value(2))
                    .andExpect(jsonPath("$.pipelines.cluster.steps[0].kind").value("extract"))
                    .andExpect(jsonPath("$.pipelines.cluster.steps[1].kind").value("generate"))
                    .andExpect(jsonPath("$.pipelines.cluster.meta.k").value(2))
                    .andExpect(jsonPath("$.pipelines.cluster.meta.kSource").value("chunks"))
                    .andExpect(jsonPath("$.pipelines.cluster.meta.learningGoal").value("가짜 학습 목표"))
                    .andExpect(jsonPath("$.pipelines.cluster.meta.concepts.length()").value(3))
                    .andExpect(jsonPath("$.metrics.cluster.positionDeciles.length()").value(10))
                    .andExpect(jsonPath("$.split").doesNotExist());
        }

        // 개념 단위 실험 3갈래 — 세 파이프라인이 한 실행에서 돌고, 문항마다 conceptIndex·개념 메타가 나오며 MISMATCH 채점이 저장된다
        @Test
        void 개념_파이프라인_3갈래는_문항마다_개념_번호와_개념_메타를_내고_개념_불일치_채점을_받는다() throws Exception {
            // given — 청크 3개(빈 줄 없음) → 단락 조각 3개. LLM 분할 응답은 조각 1 → 개념 1, 조각 2·3 → 개념 2.
            // 생성 응답은 항상 conceptIndex 1 — 개념 1 담당 호출에서는 연결, 개념 2 담당 호출에서는 OUT_OF_GROUP 연결 오류
            String token = login("sub-workbench-concept");
            String fileId = seedMarkdown(subjectOf(token));
            llmClient.structuredResponses.put("concept_segmentation", new java.util.ArrayDeque<>(List.of("""
                    {"learningGoal":"가짜 목표","concepts":[
                      {"name":"개념A","definition":"a","fragments":[1]},
                      {"name":"개념B","definition":"b","fragments":[2,3]}]}
                    """)));
            // 구간별 지식 노드 추출(cluster-concept·semantic-concept)은 구간마다 노드 3개 — 단락 3개가 한 구간이면 병합 전 후보 3개
            llmClient.structuredResponses.put("concept_nodes", new java.util.ArrayDeque<>(List.of("""
                    {"nodes":[
                      {"title":"노드A","summary":"a","key_mechanisms":["a1"],"trade_offs":[]},
                      {"title":"노드B","summary":"b","key_mechanisms":[],"trade_offs":["b1"]},
                      {"title":"노드C","summary":"c","key_mechanisms":[],"trade_offs":[]}]}
                    """)));
            llmClient.structuredResponses.put("quizzes_with_concept", new java.util.ArrayDeque<>(List.of("""
                    {"quizzes":[{"conceptIndex":1,"question":"질문?","answer":"정답","choices":["정답","오답1","오답2","오답3"]}]}
                    """)));
            // 규칙 판정 응답은 모든 호출의 1번 문항에 A5 — 판정을 켠 슬롯(cluster·semantic)은 문항이 전부 제거되고 llm-concept 는 판정을 꺼 그대로
            llmClient.structuredResponses.put("quiz_verdicts", new java.util.ArrayDeque<>(List.of("""
                    {"verdicts":[{"quiz":1,"violations":[{"rule":"A5","reason":"오답1 도 자료상 정답"}]}]}
                    """)));
            MvcResult started = mockMvc.perform(post("/api/dev/workbench/runs")
                            .header("Authorization", "Bearer " + token)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("""
                                    {"fileId": "%s", "slots": [{"pipeline": "cluster-concept", "options": {"minFragmentChars": 1}},
                                                               {"pipeline": "semantic-concept", "options": {"minFragmentChars": 1}},
                                                               {"pipeline": "llm-concept", "options": {"minFragmentChars": 1, "verify": false}}]}
                                    """.formatted(fileId)))
                    .andExpect(status().isAccepted())
                    .andReturn();
            String runId = objectMapper.readTree(started.getResponse().getContentAsString()).get("runId").asText();

            // then — 세 슬롯 모두 성공, llm-concept 는 개념 2개·연결 오류 1건, 개념 메타는 공통 키
            mockMvc.perform(get("/api/dev/workbench/runs/" + runId).header("Authorization", "Bearer " + token))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.status").value("COMPLETED"))
                    .andExpect(jsonPath("$.memberId").value(subjectOf(token)))
                    .andExpect(jsonPath("$.pipelines.cluster-concept.status").value("SUCCEEDED"))
                    .andExpect(jsonPath("$.pipelines.semantic-concept.status").value("SUCCEEDED"))
                    .andExpect(jsonPath("$.pipelines.llm-concept.status").value("SUCCEEDED"))
                    .andExpect(jsonPath("$.pipelines.llm-concept.meta.fragmentCount").value(3))
                    .andExpect(jsonPath("$.pipelines.llm-concept.meta.conceptCount").value(2))
                    .andExpect(jsonPath("$.pipelines.llm-concept.meta.concepts[1].fragments.length()").value(2))
                    .andExpect(jsonPath("$.pipelines.llm-concept.meta.conceptGroups.length()").value(2))
                    .andExpect(jsonPath("$.pipelines.llm-concept.quizzes.length()").value(2))
                    .andExpect(jsonPath("$.pipelines.llm-concept.quizzes[0].conceptIndex").value(1))
                    .andExpect(jsonPath("$.pipelines.llm-concept.quizzes[1].conceptIndex").doesNotExist())
                    .andExpect(jsonPath("$.pipelines.llm-concept.meta.linkErrors.length()").value(1))
                    .andExpect(jsonPath("$.pipelines.llm-concept.meta.linkErrors[0].reason").value("OUT_OF_GROUP"))
                    .andExpect(jsonPath("$.pipelines.llm-concept.meta.coverage.without[0]").value(2))
                    .andExpect(jsonPath("$.pipelines.llm-concept.steps[0].kind").value("segment"))
                    .andExpect(jsonPath("$.pipelines.cluster-concept.meta.concepts.length()").value(3))
                    .andExpect(jsonPath("$.pipelines.cluster-concept.meta.concepts[0].name").value("노드A"))
                    .andExpect(jsonPath("$.pipelines.cluster-concept.meta.concepts[0].definition").value("a | 메커니즘: a1"))
                    .andExpect(jsonPath("$.pipelines.cluster-concept.meta.conceptCountBeforeMerge").value(3))
                    .andExpect(jsonPath("$.pipelines.cluster-concept.meta.kSource").value("target"))
                    .andExpect(jsonPath("$.pipelines.llm-concept.meta.verify.enabled").value(false))
                    .andExpect(jsonPath("$.pipelines.llm-concept.meta.removedQuizzes.length()").value(0))
                    .andExpect(jsonPath("$.pipelines.cluster-concept.quizzes.length()").value(0))
                    .andExpect(jsonPath("$.pipelines.cluster-concept.meta.verify.enabled").value(true))
                    .andExpect(jsonPath("$.pipelines.cluster-concept.meta.verify.removedByRule").value(1))
                    .andExpect(jsonPath("$.pipelines.cluster-concept.meta.removedQuizzes[0].conceptIndex").value(1))
                    .andExpect(jsonPath("$.pipelines.cluster-concept.meta.removedQuizzes[0].question").value("질문?"))
                    .andExpect(jsonPath("$.pipelines.cluster-concept.meta.removedQuizzes[0].violations[0].rule").value("A5"))
                    .andExpect(jsonPath("$.pipelines.cluster-concept.meta.removedQuizzes[0].violations[0].source").value("JUDGE"))
                    .andExpect(jsonPath("$.pipelines.cluster-concept.steps[?(@.kind == 'verify')]").isNotEmpty())
                    .andExpect(jsonPath("$.pipelines.semantic-concept.meta.window").value(1))
                    .andExpect(jsonPath("$.pipelines.semantic-concept.meta.finalCuts").isArray())
                    .andExpect(jsonPath("$.pipelines.semantic-concept.meta.fragments[0].preview").isString());

            // and — 개념 불일치(MISMATCH) 채점이 저장된다
            mockMvc.perform(put("/api/dev/workbench/runs/" + runId + "/grades")
                            .header("Authorization", "Bearer " + token)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"llm-concept\": {\"0\": \"MISMATCH\"}, \"cluster-concept\": {\"r0\": \"WRONG_REMOVAL\"}}"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.grades.llm-concept.0").value("MISMATCH"))
                    .andExpect(jsonPath("$.grades.cluster-concept.r0").value("WRONG_REMOVAL"));
        }

        @Test
        void 슬롯_요청은_같은_파이프라인을_다른_옵션으로_나란히_실행한다() throws Exception {
            String token = login("sub-workbench-slots");
            String fileId = seedMarkdown(subjectOf(token));

            MvcResult started = mockMvc.perform(post("/api/dev/workbench/runs")
                            .header("Authorization", "Bearer " + token)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("""
                                    {"fileId": "%s", "summaryModelId": "m", "generationModelId": "test.generation-model",
                                     "slots": [{"pipeline": "cluster", "options": {"kMethod": "concepts"}},
                                               {"pipeline": "cluster", "options": {"kMethod": "dendrogram"}},
                                               {"pipeline": "baseline"}]}
                                    """.formatted(fileId)))
                    .andExpect(status().isAccepted())
                    .andExpect(jsonPath("$.pipelines[0]").value("cluster#1"))
                    .andExpect(jsonPath("$.pipelines[1]").value("cluster#2"))
                    .andExpect(jsonPath("$.pipelines[2]").value("baseline"))
                    .andReturn();
            String runId = com.jayway.jsonpath.JsonPath.read(started.getResponse().getContentAsString(), "$.runId");

            mockMvc.perform(get("/api/dev/workbench/runs/" + runId).header("Authorization", "Bearer " + token))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.status").value("COMPLETED"))
                    .andExpect(jsonPath("$.slots.length()").value(3))
                    .andExpect(jsonPath("$.slots[1].key").value("cluster#2"))
                    .andExpect(jsonPath("$.slots[1].pipeline").value("cluster"))
                    .andExpect(jsonPath("$.slots[1].options.kMethod").value("dendrogram"))
                    .andExpect(jsonPath("$.pipelines['cluster#1'].status").value("SUCCEEDED"))
                    .andExpect(jsonPath("$.pipelines['cluster#1'].meta.kMethod").value("concepts"))
                    .andExpect(jsonPath("$.pipelines['cluster#2'].meta.kMethod").value("dendrogram"))
                    .andExpect(jsonPath("$.pipelines.baseline.status").value("SUCCEEDED"))
                    .andExpect(jsonPath("$.metrics['cluster#2'].quizCount").isNumber());
        }

        @Test
        void 슬롯_옵션의_모델이_실행_기본_모델을_호출별로_덮어쓴다() throws Exception {
            String token = login("sub-workbench-slot-models");
            String fileId = seedMarkdown(subjectOf(token));

            MvcResult started = mockMvc.perform(post("/api/dev/workbench/runs")
                            .header("Authorization", "Bearer " + token)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("""
                                    {"fileId": "%s", "summaryModelId": "m", "generationModelId": "test.generation-model",
                                     "slots": [{"pipeline": "baseline", "options": {"generationModelId": "slot.gen"}},
                                               {"pipeline": "semantic", "options": {"importanceModelId": "slot.imp"}}]}
                                    """.formatted(fileId)))
                    .andExpect(status().isAccepted())
                    .andReturn();
            String runId = com.jayway.jsonpath.JsonPath.read(started.getResponse().getContentAsString(), "$.runId");

            mockMvc.perform(get("/api/dev/workbench/runs/" + runId).header("Authorization", "Bearer " + token))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.status").value("COMPLETED"))
                    .andExpect(jsonPath("$.pipelines.baseline.steps[0].modelId").value("slot.gen"))
                    .andExpect(jsonPath("$.pipelines.semantic.steps[?(@.kind=='summary')].modelId").value("m"))
                    .andExpect(jsonPath("$.pipelines.semantic.steps[?(@.kind=='allocate')].modelId").value("slot.imp"))
                    .andExpect(jsonPath("$.pipelines.semantic.steps[?(@.kind=='generate')].modelId")
                            .value("test.generation-model"));
        }

        @Test
        void 실행_단위_모델을_모두_생략하면_서버_기본_모델로_돈다() throws Exception {
            String token = login("sub-workbench-default-models");
            String fileId = seedMarkdown(subjectOf(token));

            MvcResult started = mockMvc.perform(post("/api/dev/workbench/runs")
                            .header("Authorization", "Bearer " + token)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("""
                                    {"fileId": "%s", "slots": [{"pipeline": "semantic"}]}
                                    """.formatted(fileId)))
                    .andExpect(status().isAccepted())
                    .andReturn();
            String runId = com.jayway.jsonpath.JsonPath.read(started.getResponse().getContentAsString(), "$.runId");

            mockMvc.perform(get("/api/dev/workbench/runs/" + runId).header("Authorization", "Bearer " + token))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.status").value("COMPLETED"))
                    .andExpect(jsonPath("$.summaryModelId").value("test.summary-model"))
                    .andExpect(jsonPath("$.pipelines.semantic.steps[?(@.kind=='summary')].modelId").value("test.summary-model"))
                    // 생성 모델은 운영 생성 모델 설정(app.review.generation.cluster.generation-model-id) — "(기본)" 표시와 같은 값이
                    // 실제 호출·기록에 쓰인다 (DEV-590). 테스트 설정은 app.ai.bedrock.sdk.model-id 와 같다
                    .andExpect(jsonPath("$.pipelines.semantic.steps[?(@.kind=='generate')].modelId",
                            org.hamcrest.Matchers.everyItem(
                                    org.hamcrest.Matchers.equalTo("us.anthropic.claude-sonnet-4-5-20250929-v1:0"))));
        }

        @Test
        void 채점을_저장하면_응답에_grades가_실리고_잘못된_값은_400이다() throws Exception {
            String token = login("sub-workbench-grade");
            String fileId = seedMarkdown(subjectOf(token));
            String runId = startRun(token, fileId, "[\"baseline\"]");

            mockMvc.perform(put("/api/dev/workbench/runs/" + runId + "/grades")
                            .header("Authorization", "Bearer " + token)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("""
                                    {"baseline": {"0": "FAIL"}}
                                    """))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.grades.baseline['0']").value("FAIL"));
            mockMvc.perform(get("/api/dev/workbench/runs/" + runId).header("Authorization", "Bearer " + token))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.grades.baseline['0']").value("FAIL"));
            mockMvc.perform(put("/api/dev/workbench/runs/" + runId + "/grades")
                            .header("Authorization", "Bearer " + token)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("""
                                    {"baseline": {"0": "MAYBE"}}
                                    """))
                    .andExpect(status().isBadRequest());
        }

        @Test
        void 청킹_오버라이드는_응답에_기록되고_잘못된_값은_400이다() throws Exception {
            String token = login("sub-workbench-split");
            String fileId = seedMarkdown(subjectOf(token));

            // when — force > min 위반
            mockMvc.perform(post("/api/dev/workbench/runs")
                            .header("Authorization", "Bearer " + token)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("""
                                    {"fileId": "%s", "pipelines": ["baseline"], "summaryModelId": "m",
                                     "split": {"minChars": 100, "maxChars": 3000, "forceMergeChars": 200}}
                                    """.formatted(fileId)))
                    .andExpect(status().isBadRequest());

            // and — 정상 오버라이드는 기록된다
            MvcResult started = mockMvc.perform(post("/api/dev/workbench/runs")
                            .header("Authorization", "Bearer " + token)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("""
                                    {"fileId": "%s", "pipelines": ["baseline"], "summaryModelId": "m", "label": "레시피 재현",
                                     "split": {"minChars": 500, "maxChars": 3000, "forceMergeChars": 150}}
                                    """.formatted(fileId)))
                    .andExpect(status().isAccepted())
                    .andReturn();
            String runId = com.jayway.jsonpath.JsonPath.read(started.getResponse().getContentAsString(), "$.runId");
            mockMvc.perform(get("/api/dev/workbench/runs/" + runId).header("Authorization", "Bearer " + token))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.split.minChars").value(500))
                    .andExpect(jsonPath("$.split.forceMergeChars").value(150))
                    .andExpect(jsonPath("$.label").value("레시피 재현"))
                    .andExpect(jsonPath("$.pipelines.baseline.meta.budget").isNumber());
        }
    }

    @Nested
    class 실패 {

        @Test
        void 알_수_없는_파이프라인이면_400() throws Exception {
            String token = login("sub-workbench-bad-pipeline");
            String fileId = seedMarkdown(subjectOf(token));

            mockMvc.perform(post("/api/dev/workbench/runs")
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

            mockMvc.perform(post("/api/dev/workbench/runs")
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

            mockMvc.perform(get("/api/dev/workbench/runs/" + runId)
                            .header("Authorization", "Bearer " + other))
                    .andExpect(status().isForbidden());
            mockMvc.perform(get("/api/dev/workbench/runs/ghost")
                            .header("Authorization", "Bearer " + owner))
                    .andExpect(status().isNotFound());
        }
    }
}
