package kr.moondeuk.api.review.workbench.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import kr.moondeuk.api.review.workbench.domain.PipelineMetrics;
import kr.moondeuk.api.review.workbench.domain.PipelineOutcome;
import kr.moondeuk.api.review.workbench.domain.PipelineResult;
import kr.moondeuk.api.review.workbench.domain.PipelineResult.GeneratedQuiz;
import kr.moondeuk.api.review.workbench.domain.Provenance;
import kr.moondeuk.api.review.workbench.domain.WorkbenchRun;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;

class WorkbenchRunFileStoreTest {

    @TempDir
    Path tempDir;

    @Test
    void 실행을_runId_이름의_JSON_파일로_저장하고_디렉터리를_만든다() throws Exception {
        // given — 아직 없는 하위 디렉터리
        Path outputDir = tempDir.resolve("runs/nested");
        WorkbenchRunFileStore store = new WorkbenchRunFileStore(outputDir.toString());
        PipelineResult result = new PipelineResult(
                List.of(new GeneratedQuiz("q", "a", List.of("a", "b"), new Provenance(0, 1))),
                List.of(new PipelineResult.Group(1, 0, 1, List.of("k"), 1)), List.of(), Map.of("note", "x"));
        WorkbenchRun run = WorkbenchRun.start("run-1", "m", "f", "model", List.of("v4"), 1,
                        Instant.parse("2026-08-25T00:00:00Z"))
                .withOutcome("v4", PipelineOutcome.succeeded(result, 3L))
                .completed(Map.of("v4", new PipelineMetrics(1, null, 0, 0, 10, 3L)),
                        Instant.parse("2026-08-25T00:00:05Z"));

        // when
        Path saved = store.save(run);

        // then
        assertThat(saved).isEqualTo(outputDir.resolve("run-1.json"));
        assertThat(Files.exists(saved)).isTrue();
        JsonNode json = new ObjectMapper().readTree(Files.readString(saved));
        assertThat(json.get("runId").asText()).isEqualTo("run-1");
        assertThat(json.get("status").asText()).isEqualTo("COMPLETED");
        assertThat(json.get("createdAt").asText()).isEqualTo("2026-08-25T00:00:00Z");
        assertThat(json.get("pipelines").get("v4").get("quizzes").get(0).get("provenance").get("chunkStart").asInt())
                .isZero();
        assertThat(json.get("metrics").get("v4").get("estimatedTokens").asInt()).isEqualTo(10);
        assertThat(json.get("pipelines").get("v4").get("meta").get("note").asText()).isEqualTo("x");
    }
}
