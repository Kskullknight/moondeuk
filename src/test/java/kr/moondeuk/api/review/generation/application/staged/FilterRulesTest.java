package kr.moondeuk.api.review.generation.application.staged;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import kr.moondeuk.api.support.StagedPromptsSupport;

// 필터 규칙표 트랙 조정(DEV-630) — 실제 staged-filter-user.st 원문에 줄 단위로 적용한다. 조정이 없으면 원문과 바이트까지 같다.
class FilterRulesTest {

    private final String source = StagedPromptsSupport.realDefaults().defaults().filterUser();

    @Nested
    class 제외 {

        @Test
        void 제외할_규칙이_없으면_원문과_같다() {
            assertThat(FilterRules.apply(source, Set.of(), Map.of())).isEqualTo(source);
        }

        @Test
        void Q4를_빼면_규칙표_줄과_보충_설명_줄이_빠진다() {
            // when
            String result = FilterRules.apply(source, Set.of("Q4"), Map.of());

            // then — 다른 규칙과 그 보충 설명은 남는다
            assertThat(result).doesNotContain("\nQ4. ").doesNotContain("\n- Q4 는 ");
            assertThat(result).contains("\nQ3. ").contains("\n- Q6 은 ");
        }

        @Test
        void Q1을_빼면_규칙표_줄만_빠진다() {
            // when
            String result = FilterRules.apply(source, Set.of("Q1"), Map.of());

            // then
            assertThat(result).doesNotContain("\nQ1. ");
            assertThat(result.lines().count()).isEqualTo(source.lines().count() - 1);
        }

        @Test
        void 없는_규칙_ID는_무시한다() {
            assertThat(FilterRules.apply(source, Set.of("Z9"), Map.of("Z8", "Z8. 없음"))).isEqualTo(source);
        }
    }

    @Nested
    class 교체 {

        @Test
        void 교체할_규칙은_규칙표_줄만_바꾸고_보충_설명은_남긴다() {
            // when
            String result = FilterRules.apply(source, Set.of(), Map.of("Q4", "Q4. 바꾼 규칙"));

            // then
            assertThat(result).contains("\nQ4. 바꾼 규칙\n").contains("\n- Q4 는 ");
            assertThat(result.lines().count()).isEqualTo(source.lines().count());
        }
    }
}
