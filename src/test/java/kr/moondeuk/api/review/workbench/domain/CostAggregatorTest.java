package kr.moondeuk.api.review.workbench.domain;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

class CostAggregatorTest {

    @Test
    void 파이프라인별로_호출_수와_토큰_비용을_합산하고_문항당_비용을_낸다() {
        // given
        List<TracedLlmCall> calls = List.of(
                new TracedLlmCall("semantic", "sonnet", 1000, 100, 0.05),
                new TracedLlmCall("semantic", "qwen", 500, 50, 0.01),
                new TracedLlmCall("baseline", "sonnet", 3000, 200, 0.10));

        // when
        Map<String, PipelineCost> costs = CostAggregator.aggregate(calls, Map.of("semantic", 12, "baseline", 0));

        // then
        PipelineCost semantic = costs.get("semantic");
        assertThat(semantic.llmCalls()).isEqualTo(2);
        assertThat(semantic.promptTokens()).isEqualTo(1500);
        assertThat(semantic.completionTokens()).isEqualTo(150);
        assertThat(semantic.costUsd()).isCloseTo(0.06, within(1e-9));
        assertThat(semantic.costPerQuizUsd()).isCloseTo(0.005, within(1e-9));
        assertThat(semantic.unpricedModels()).isEmpty();
        assertThat(costs.get("baseline").costPerQuizUsd()).isNull();
    }

    @Test
    void 가격표에_없는_모델은_비용에서_빠지고_미등록_목록에_남는다() {
        // given
        List<TracedLlmCall> calls = List.of(
                new TracedLlmCall("refine", "deepseek.v3.2", 100, 10, null),
                new TracedLlmCall("refine", "sonnet", 100, 10, 0.02),
                new TracedLlmCall("refine", "deepseek.v3.2", 100, 10, null));

        // when
        PipelineCost refine = CostAggregator.aggregate(calls, Map.of("refine", 4)).get("refine");

        // then
        assertThat(refine.llmCalls()).isEqualTo(3);
        assertThat(refine.costUsd()).isCloseTo(0.02, within(1e-9));
        assertThat(refine.unpricedModels()).containsExactly("deepseek.v3.2");
    }

    @Test
    void 파이프라인_메타가_없는_호출은_unknown으로_모인다() {
        Map<String, PipelineCost> costs = CostAggregator.aggregate(
                List.of(new TracedLlmCall(null, "m", 1, 1, 0.001)), Map.of());
        assertThat(costs).containsOnlyKeys("unknown");
    }
}
