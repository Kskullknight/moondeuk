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
                List.of(new PipelineResult.Group(1, 0, 1, 5, "근거", 1, 1)), List.of(), Map.of("note", "x"));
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

    @Test
    void 저장한_실행을_파일에서_다시_읽으면_같은_실행이_되고_없는_runId_와_이상한_이름은_empty() throws Exception {
        // given — 개념 번호·흩어진 출처·채점·실패 슬롯이 섞인 실행
        WorkbenchRunFileStore store = new WorkbenchRunFileStore(tempDir.toString());
        PipelineResult result = new PipelineResult(
                List.of(new GeneratedQuiz("q", "a", List.of("a", "b", "c", "d"), Provenance.scattered(List.of(2, 0)), 3)),
                List.of(new PipelineResult.Group(1, 0, 3, 0, null, 3, 1, List.of(0, 2))),
                List.of(new kr.moondeuk.api.review.generation.application.dto.LlmCallRecord("generate", 1, "m", 10, 5, 7L)),
                Map.of("concepts", List.of(Map.of("index", 3, "name", "PCB"))));
        WorkbenchRun run = WorkbenchRun.start("run-2", "member-9", "f", "model", List.of("llm-concept", "bad"), 4,
                        Instant.parse("2026-10-14T00:00:00Z"))
                .withOutcome("llm-concept", PipelineOutcome.succeeded(result, 3L))
                .withOutcome("bad", PipelineOutcome.failed(new IllegalStateException("boom"), 1L))
                .completed(Map.of("llm-concept", new PipelineMetrics(1, null, 0, 0, 10, 3L)),
                        Instant.parse("2026-10-14T00:00:05Z"))
                .withGrades(Map.of("llm-concept", Map.of("0", "MISMATCH")));
        store.save(run);

        // when
        WorkbenchRun loaded = store.load("run-2").orElseThrow();

        // then — 소유자·상태·문항(개념 번호·출처)·실패 사유·채점이 그대로
        assertThat(loaded.memberId()).isEqualTo("member-9");
        assertThat(loaded.status()).isEqualTo(run.status());
        assertThat(loaded.pipelineIds()).containsExactly("llm-concept", "bad");
        GeneratedQuiz quiz = loaded.outcomes().get("llm-concept").result().quizzes().get(0);
        assertThat(quiz.conceptIndex()).isEqualTo(3);
        assertThat(quiz.provenance().chunks()).containsExactly(0, 2);
        assertThat(loaded.outcomes().get("bad").result()).isNull();
        assertThat(loaded.outcomes().get("bad").error()).contains("boom");
        assertThat(loaded.grades()).isEqualTo(run.grades());
        assertThat(loaded.createdAt()).isEqualTo(run.createdAt());
        assertThat(((List<?>) loaded.outcomes().get("llm-concept").result().meta().get("concepts"))).hasSize(1);

        assertThat(store.load("nope")).isEmpty();
        assertThat(store.load("../etc/passwd")).isEmpty();
    }
}
