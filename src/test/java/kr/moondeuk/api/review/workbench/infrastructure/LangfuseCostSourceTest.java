package kr.moondeuk.api.review.workbench.infrastructure;

import com.fasterxml.jackson.databind.ObjectMapper;
import kr.moondeuk.api.review.workbench.domain.TracedLlmCall;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class LangfuseCostSourceTest {

    @Test
    void observations_응답에서_파이프라인_모델_토큰_비용을_읽는다() throws Exception {
        // given — Langfuse GET /api/public/v2/observations 응답 형태.
        // 두 번째 관측은 model definition 미매칭(totalCost null),
        // 세 번째 관측은 다른 실행(workbench_run_id 불일치) — 서버 필터와 무관하게 파서가 걸러야 한다.
        String json = """
                {"data": [
                  {"id": "a", "type": "GENERATION", "providedModelName": "us.anthropic.claude-sonnet-4-6",
                   "usageDetails": {"input": 15673, "output": 118, "total": 15791}, "totalCost": 0.0536679,
                   "metadata": {"workbench_run_id": "r1", "workbench_pipeline": "semantic"}},
                  {"id": "b", "type": "GENERATION", "providedModelName": "qwen.qwen3-next-80b-a3b",
                   "usageDetails": {"input": 900, "output": 40, "total": 940}, "totalCost": null,
                   "metadata": {"workbench_run_id": "r1", "workbench_pipeline": "refine"}},
                  {"id": "c", "type": "GENERATION", "providedModelName": "us.anthropic.claude-sonnet-4-6",
                   "usageDetails": {"input": 1, "output": 1, "total": 2}, "totalCost": 0.1,
                   "metadata": {"workbench_run_id": "other", "workbench_pipeline": "semantic"}}
                ], "meta": {"cursor": null}}
                """;

        // when
        List<TracedLlmCall> calls = LangfuseCostSource.parseCalls(new ObjectMapper().readTree(json), "r1");

        // then
        assertThat(calls).hasSize(2);
        assertThat(calls.get(0)).isEqualTo(new TracedLlmCall("semantic", "us.anthropic.claude-sonnet-4-6", 15673, 118,
                0.0536679));
        assertThat(calls.get(1).totalCostUsd()).isNull();
        assertThat(calls.get(1).pipeline()).isEqualTo("refine");
    }

    @Test
    void 트레이싱이_꺼져_있으면_조회_전에_설정_예외를_던진다() {
        LangfuseCostSource source = new LangfuseCostSource(false, "pk", "sk", "http://localhost:1");

        assertThatThrownBy(() -> source.fetch("r1")).isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("트레이싱");
    }

    @Test
    void API_키가_비어_있어도_설정_예외다() {
        LangfuseCostSource source = new LangfuseCostSource(true, "pk", " ", "http://localhost:1");

        assertThatThrownBy(() -> source.fetch("r1")).isInstanceOf(IllegalStateException.class);
    }
}
