package kr.moondeuk.api.review.workbench.infrastructure;

import com.fasterxml.jackson.databind.ObjectMapper;
import kr.moondeuk.api.review.workbench.domain.TracedLlmCall;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class LangSmithCostSourceTest {

    @Test
    void runs_query_응답에서_파이프라인_모델_토큰_비용을_읽는다() throws Exception {
        // given — 실제 LangSmith 응답 형태. 두 번째 run은 가격표 미매칭(total_cost null)
        String json = """
                {"runs": [
                  {"id": "a", "prompt_tokens": 15673, "completion_tokens": 118, "total_cost": 0.0536679,
                   "extra": {"metadata": {"ls_model_name": "us.anthropic.claude-sonnet-4-6",
                                          "workbench_run_id": "r1", "workbench_pipeline": "semantic"}}},
                  {"id": "b", "prompt_tokens": 900, "completion_tokens": 40, "total_cost": null,
                   "extra": {"metadata": {"ls_model_name": "qwen.qwen3-next-80b-a3b",
                                          "workbench_run_id": "r1", "workbench_pipeline": "refine"}}}
                ], "cursors": {"next": null}}
                """;

        // when
        List<TracedLlmCall> calls = LangSmithCostSource.parseCalls(new ObjectMapper().readTree(json));

        // then
        assertThat(calls).hasSize(2);
        assertThat(calls.get(0)).isEqualTo(new TracedLlmCall("semantic", "us.anthropic.claude-sonnet-4-6", 15673, 118,
                0.0536679));
        assertThat(calls.get(1).totalCostUsd()).isNull();
        assertThat(calls.get(1).pipeline()).isEqualTo("refine");
    }

    @Test
    void 트레이싱이_꺼져_있으면_조회_전에_설정_예외를_던진다() {
        LangSmithCostSource source = new LangSmithCostSource(false, "key", "proj", "http://localhost:1");

        assertThatThrownBy(() -> source.fetch("r1")).isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("트레이싱");
    }

    @Test
    void API_키가_비어_있어도_설정_예외다() {
        LangSmithCostSource source = new LangSmithCostSource(true, " ", "proj", "http://localhost:1");

        assertThatThrownBy(() -> source.fetch("r1")).isInstanceOf(IllegalStateException.class);
    }
}
