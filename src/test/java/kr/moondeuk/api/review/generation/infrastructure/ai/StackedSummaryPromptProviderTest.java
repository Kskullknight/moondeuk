package kr.moondeuk.api.review.generation.infrastructure.ai;

import static org.assertj.core.api.Assertions.assertThat;

import kr.moondeuk.api.support.StackedSummaryPrompts;

import org.junit.jupiter.api.Test;

class StackedSummaryPromptProviderTest {

    private final StackedSummaryPromptProvider provider = StackedSummaryPrompts.realProvider();

    @Test
    void 시스템_프롬프트는_목표_길이_압축과_개념_우선_보존을_지시한다() {
        String prompt = provider.systemPrompt();

        assertThat(prompt).contains("개념");
        assertThat(prompt).contains("목표 길이");
    }

    @Test
    void 첫_단계_프롬프트는_두_청크와_목표_길이를_포함한다() {
        String prompt = provider.firstUserPrompt("청크A 내용", "청크B 내용", 1500);

        assertThat(prompt).contains("청크A 내용").contains("청크B 내용");
        assertThat(prompt).contains("1500자");
    }

    @Test
    void 롤링_프롬프트는_기존_요약과_새_청크를_구분하고_목표_길이를_포함한다() {
        String prompt = provider.rollingUserPrompt("지금까지의 요약", "새 청크", 2000);

        assertThat(prompt).contains("지금까지의 요약").contains("새 청크");
        // 요약이 새 청크보다 앞에 와야 한다 — 문서 순서 보존
        assertThat(prompt.indexOf("지금까지의 요약")).isLessThan(prompt.indexOf("새 청크"));
        assertThat(prompt).contains("2000자");
    }

    @Test
    void 재압축_프롬프트는_요약_본문을_포함하고_압축_강화를_지시한다() {
        String prompt = provider.compressUserPrompt("긴 요약");

        assertThat(prompt).contains("긴 요약");
        assertThat(prompt).contains("압축");
    }
}
