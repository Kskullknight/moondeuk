package kr.moondeuk.api.review.workbench.domain;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class WorkbenchRunTest {

    private static final Instant T0 = Instant.parse("2026-08-25T00:00:00Z");

    private static WorkbenchRun run() {
        return WorkbenchRun.start("run-1", "member-1", "file-1", "model", List.of("v4", "refine"), 3, T0);
    }

    @Test
    void 시작_시_모든_파이프라인이_RUNNING이고_실행도_RUNNING이다() {
        // when
        WorkbenchRun run = run();

        // then
        assertThat(run.status()).isEqualTo(RunStatus.RUNNING);
        assertThat(run.outcomes()).containsOnlyKeys("v4", "refine");
        assertThat(run.outcomes().values()).allSatisfy(o -> assertThat(o.status()).isEqualTo(PipelineStatus.RUNNING));
        assertThat(run.isOwnedBy("member-1")).isTrue();
        assertThat(run.isOwnedBy("other")).isFalse();
    }

    @Test
    void 슬롯별_청크_수를_기록하면_실행_청크_수는_최대값이_되고_기록_없는_슬롯은_그_값으로_후퇴한다() {
        // when — 텍스트 변환 실행은 시작 시 0 이고 그룹이 끝날 때마다 채워진다
        WorkbenchRun after = run().withSlotChunkCounts(List.of("v4"), 5);

        // then
        assertThat(after.chunkCountOf("v4")).isEqualTo(5);
        assertThat(after.chunkCountOf("refine")).isEqualTo(5);
        assertThat(after.chunkCount()).isEqualTo(5);
        assertThat(after.withSlotChunkCounts(List.of("refine"), 2).chunkCountOf("refine")).isEqualTo(2);
        assertThat(after.withSlotChunkCounts(List.of("refine"), 2).chunkCount()).isEqualTo(5);
        assertThat(after.slotChunkCounts()).containsExactly(Map.entry("v4", 5));
        assertThat(run().slotChunkCounts()).isEmpty();
    }

    @Test
    void 결과_반영은_새_인스턴스를_돌려주고_원본은_바뀌지_않는다() {
        // given
        WorkbenchRun before = run();
        PipelineResult result = new PipelineResult(List.of(), List.of(), List.of(), Map.of());

        // when
        WorkbenchRun after = before.withOutcome("v4", PipelineOutcome.succeeded(result, 10L));

        // then
        assertThat(before.outcomes().get("v4").status()).isEqualTo(PipelineStatus.RUNNING);
        assertThat(after.outcomes().get("v4").status()).isEqualTo(PipelineStatus.SUCCEEDED);
        assertThat(after.outcomes().get("refine").status()).isEqualTo(PipelineStatus.RUNNING);
    }

    @Test
    void 실패_결과는_예외_클래스와_메시지를_담는다() {
        // when
        PipelineOutcome outcome = PipelineOutcome.failed(new IllegalStateException("마진 초과"), 5L);

        // then
        assertThat(outcome.status()).isEqualTo(PipelineStatus.FAILED);
        assertThat(outcome.error()).contains("IllegalStateException").contains("마진 초과");
        assertThat(outcome.result()).isNull();
    }

    @Test
    void 완료_시_메트릭과_종료_시각이_기록된다() {
        // given
        PipelineMetrics metrics = new PipelineMetrics(2, null, 0, 0.0, 100, 10L);

        // when
        WorkbenchRun done = run().completed(Map.of("v4", metrics), T0.plusSeconds(5));

        // then
        assertThat(done.status()).isEqualTo(RunStatus.COMPLETED);
        assertThat(done.metrics()).containsKey("v4");
        assertThat(done.finishedAt()).isEqualTo(T0.plusSeconds(5));
        assertThat(done.persistError()).isNull();
        assertThat(done.withPersistError("디스크 없음").persistError()).isEqualTo("디스크 없음");
    }

    @Test
    void 청킹_오버라이드는_상태_전이_후에도_유지된다() {
        SplitOptions split = new SplitOptions(500, null, null);
        WorkbenchRun run = run().withSplit(split).completed(Map.of(), T0);
        assertThat(run.split()).isEqualTo(split);
        assertThat(run().split()).isNull();
    }
}
