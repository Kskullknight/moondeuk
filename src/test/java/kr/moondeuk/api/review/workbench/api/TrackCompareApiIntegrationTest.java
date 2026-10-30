package kr.moondeuk.api.review.workbench.api;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;

import com.jayway.jsonpath.JsonPath;

import kr.moondeuk.api.content.domain.Content;
import kr.moondeuk.api.content.repository.ContentRepository;
import kr.moondeuk.api.content.domain.FileType;
import kr.moondeuk.api.support.AbstractApiIntegrationTest;
import kr.moondeuk.api.support.FakeLlmClient;
import kr.moondeuk.api.support.FakeS3ContentReader;

// 트랙 비교 API(/api/dev/track-compare, DEV-630) — 실 S3·LLM·임베딩 호출 금지(페이크). 실행기는 동기라 202 직후 GET 이 완료 상태다.
class TrackCompareApiIntegrationTest extends AbstractApiIntegrationTest {

    @Autowired
    ContentRepository contentRepository;

    @Autowired
    FakeS3ContentReader s3ContentReader;

    @Autowired
    FakeLlmClient llmClient;

    @BeforeEach
    void resetFake() {
        llmClient.structuredResponses.clear();
        llmClient.structuredPrompts.clear();
        llmClient.structuredErrors.clear();
        llmClient.structuredResponses.put("knowledge_type", new ArrayDeque<>(List.of("""
                {"knowledgeType":"FACT","reason":"용어 정의 나열"}
                """)));
        llmClient.structuredResponses.put("concepts", new ArrayDeque<>(List.of("""
                {"title":"T","learningGoal":"목표","concepts":["TCP: 연결형 프로토콜"]}
                """)));
        llmClient.structuredResponses.put("quizzes_with_evidence", new ArrayDeque<>(List.of("""
                {"quizzes":[{"conceptIndex":1,"question":"TCP 의 연결 방식은?","answer":"연결형",
                  "choices":["연결형","비연결형","무상태","브로드캐스트"],"negative":false,"evidence":"TCP 는 연결형 프로토콜이다."}]}
                """)));
        llmClient.structuredResponses.put("quiz_filter", new ArrayDeque<>(List.of("""
                {"verdicts":[{"quiz":1,"keep":true,"reason":"ok","score":90}]}
                """)));
    }

    private String seedMarkdown(String memberId) {
        String url = "https://test-bucket.s3.us-east-1.amazonaws.com/member/" + memberId + "/"
                + UUID.randomUUID() + ".md";
        s3ContentReader.register(url, "TCP 는 연결형 프로토콜이다. UDP 는 비연결형 프로토콜이다.".getBytes(StandardCharsets.UTF_8));
        Content content = contentRepository.save(Content.create(
                UUID.randomUUID().toString(), memberId, "노트.md", FileType.MD, 42L, url));
        return content.getId();
    }

    private String startRun(String token, String fileId, String label) throws Exception {
        String body = mockMvc.perform(post("/api/dev/track-compare/runs")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"fileId": "%s", "label": "%s"}
                                """.formatted(fileId, label)))
                .andExpect(status().isAccepted())
                .andReturn().getResponse().getContentAsString();
        return JsonPath.read(body, "$.runId");
    }

    @Nested
    class 실행 {

        @Test
        void 실행을_시작하면_202와_runId를_준다() throws Exception {
            String token = login("sub-track-compare-run");
            String fileId = seedMarkdown(subjectOf(token));

            String runId = startRun(token, fileId, "실험");

            mockMvc.perform(get("/api/dev/track-compare/runs/" + runId).header("Authorization", "Bearer " + token))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.status").value("COMPLETED"))
                    .andExpect(jsonPath("$.fileName").value("노트.md"))
                    .andExpect(jsonPath("$.chunks[0].off.knowledgeType").doesNotExist())
                    .andExpect(jsonPath("$.chunks[0].on.knowledgeType").value("FACT"))
                    .andExpect(jsonPath("$.chunks[0].on.routeReason").value("용어 정의 나열"))
                    .andExpect(jsonPath("$.summary.trackCounts.FACT").isNumber());
        }

        @Test
        void 남의_파일이면_403() throws Exception {
            String owner = login("sub-track-compare-owner");
            String other = login("sub-track-compare-other");
            String fileId = seedMarkdown(subjectOf(owner));

            mockMvc.perform(post("/api/dev/track-compare/runs")
                            .header("Authorization", "Bearer " + other)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"fileId\": \"" + fileId + "\"}"))
                    .andExpect(status().isForbidden());
        }

        @Test
        void 없는_파일이면_404() throws Exception {
            String token = login("sub-track-compare-missing-file");

            mockMvc.perform(post("/api/dev/track-compare/runs")
                            .header("Authorization", "Bearer " + token)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"fileId\": \"no-such-file\"}"))
                    .andExpect(status().isNotFound());
        }

        @Test
        void 없는_실행이면_404() throws Exception {
            String token = login("sub-track-compare-missing-run");

            mockMvc.perform(get("/api/dev/track-compare/runs/no-such-run").header("Authorization", "Bearer " + token))
                    .andExpect(status().isNotFound());
        }

        @Test
        void 실행_목록은_최신순이다() throws Exception {
            String token = login("sub-track-compare-list");
            String fileId = seedMarkdown(subjectOf(token));
            String first = startRun(token, fileId, "첫째");
            String second = startRun(token, fileId, "둘째");

            mockMvc.perform(get("/api/dev/track-compare/runs").header("Authorization", "Bearer " + token))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$[0].runId").value(second))
                    .andExpect(jsonPath("$[1].runId").value(first))
                    .andExpect(jsonPath("$[1].cacheHit").value(false))
                    .andExpect(jsonPath("$[0].cacheHit").value(true));
        }
    }
}
