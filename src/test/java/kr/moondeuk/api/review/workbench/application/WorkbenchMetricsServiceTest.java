package kr.moondeuk.api.review.workbench.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import kr.moondeuk.api.review.generation.application.dto.LlmCallRecord;
import kr.moondeuk.api.review.generation.infrastructure.ai.EmbeddingClient;
import kr.moondeuk.api.review.workbench.domain.PipelineMetrics;
import kr.moondeuk.api.review.workbench.domain.PipelineOutcome;
import kr.moondeuk.api.review.workbench.domain.PipelineResult;
import kr.moondeuk.api.review.workbench.domain.PipelineResult.GeneratedQuiz;
import kr.moondeuk.api.review.workbench.domain.Provenance;
import kr.moondeuk.api.review.workbench.domain.WorkbenchRun;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Map;

class WorkbenchMetricsServiceTest {

    private static GeneratedQuiz quiz(String question, Provenance provenance) {
        return new GeneratedQuiz(question, "정답", List.of("정답", "오답"), provenance);
    }

    @Test
    void 성공한_파이프라인마다_질문_임베딩으로_지표를_계산하고_실패는_건너뛴다() {
        // given — ok: 문항 2개(동일 질문 → 중복 1쌍), fail: 실패
        EmbeddingClient embeddingClient = mock(EmbeddingClient.class);
        when(embeddingClient.embedAll(anyList())).thenReturn(List.of(new float[]{1f, 0f}, new float[]{1f, 0f}));
        PipelineResult result = new PipelineResult(
                List.of(quiz("q", new Provenance(0, 1)), quiz("q", new Provenance(3, 4))),
                List.of(), List.of(new LlmCallRecord("generate", 1, null, 100, 50, 7L)), Map.of());
        WorkbenchRun run = WorkbenchRun.start("r", "m", "f", "model", List.of("ok", "fail"), 4, Instant.EPOCH)
                .withOutcome("ok", PipelineOutcome.succeeded(result, 42L))
                .withOutcome("fail", PipelineOutcome.failed(new RuntimeException("x"), 1L));

        // when
        Map<String, PipelineMetrics> metrics = new WorkbenchMetricsService(embeddingClient, 0.9).compute(run);

        // then
        assertThat(metrics).containsOnlyKeys("ok");
        PipelineMetrics ok = metrics.get("ok");
        assertThat(ok.quizCount()).isEqualTo(2);
        assertThat(ok.positionDeciles()[0]).isEqualTo(1);
        assertThat(ok.positionDeciles()[7]).isEqualTo(1);
        assertThat(ok.duplicatePairs()).isEqualTo(1);
        assertThat(ok.duplicateRate()).isEqualTo(1.0);
        assertThat(ok.estimatedTokens()).isEqualTo(150);
        assertThat(ok.durationMs()).isEqualTo(42L);
    }

    @Test
    void 위치_십분위는_슬롯별_청크_수를_기준으로_계산한다() {
        // given — 실행 청크 4, ok 슬롯만 8청크(텍스트 변환 모델이 달라 청크가 더 잘게 나뉜 경우)
        EmbeddingClient embeddingClient = mock(EmbeddingClient.class);
        PipelineResult result = new PipelineResult(
                List.of(quiz("q", new Provenance(3, 4))), List.of(), List.of(), Map.of());
        WorkbenchRun run = WorkbenchRun.start("r", "m", "f", "model", List.of("ok"), 4, Instant.EPOCH)
                .withSlotChunkCounts(List.of("ok"), 8)
                .withOutcome("ok", PipelineOutcome.succeeded(result, 1L));

        // when
        Map<String, PipelineMetrics> metrics = new WorkbenchMetricsService(embeddingClient, 0.9).compute(run);

        // then — 3/8 → 4번째 십분위, 3/4 였다면 8번째
        assertThat(metrics.get("ok").positionDeciles()[3]).isEqualTo(1);
        assertThat(metrics.get("ok").positionDeciles()[7]).isZero();
    }

    @Test
    void 문항이_없으면_임베딩을_호출하지_않는다() {
        // given
        EmbeddingClient embeddingClient = mock(EmbeddingClient.class);
        WorkbenchRun run = WorkbenchRun.start("r", "m", "f", "model", List.of("ok"), 4, Instant.EPOCH)
                .withOutcome("ok", PipelineOutcome.succeeded(
                        new PipelineResult(List.of(), List.of(), List.of(), Map.of()), 1L));

        // when
        Map<String, PipelineMetrics> metrics = new WorkbenchMetricsService(embeddingClient, 0.9).compute(run);

        // then
        verify(embeddingClient, never()).embedAll(anyList());
        assertThat(metrics.get("ok").quizCount()).isZero();
        assertThat(metrics.get("ok").positionDeciles()).containsOnly(0);
    }
}
