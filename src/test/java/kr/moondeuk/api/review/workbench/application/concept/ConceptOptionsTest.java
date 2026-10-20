package kr.moondeuk.api.review.workbench.application.concept;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import kr.moondeuk.api.review.workbench.application.pipeline.PipelineContext;
import kr.moondeuk.api.review.generation.domain.sentence.FragmentSplitter.Unit;

// 개념 파이프라인 공통 옵션 — 과생성 배수·판정 켬/끔 추가(기본 2배·켬). 생성 요청 수 = 개념당 문항 × 배수
class ConceptOptionsTest {

    private static PipelineContext context(Map<String, Object> options) {
        return new PipelineContext(() -> List.of(), "sum", "gen", 1, options);
    }

    @Test
    void 기본값은_과생성_2배에_판정_켬이고_생성_요청_수는_곱이다() {
        ConceptOptions options = ConceptOptions.from(context(Map.of()));

        assertThat(options.quizzesPerConcept()).isEqualTo(3);
        assertThat(options.overgenerate()).isEqualTo(2);
        assertThat(options.verify()).isTrue();
        assertThat(options.generatedPerConcept()).isEqualTo(6);
    }

    @Test
    void 슬롯_옵션으로_배수와_판정을_바꾼다() {
        ConceptOptions options = ConceptOptions.from(context(Map.of("overgenerate", 1, "verify", "false")));

        assertThat(options.overgenerate()).isEqualTo(1);
        assertThat(options.verify()).isFalse();
        assertThat(options.generatedPerConcept()).isEqualTo(3);
    }

    @Test
    void 배수가_1_미만이면_거부한다() {
        assertThatThrownBy(() -> new ConceptOptions(Unit.PARAGRAPH, 80, 3, 3, "v5", 0, true))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
