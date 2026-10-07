package kr.moondeuk.api.review.generation.infrastructure.ai;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

import kr.moondeuk.api.support.PdfTranscribePrompts;

class PdfTranscribePromptProviderTest {

    private final PdfTranscribePromptProvider provider = PdfTranscribePrompts.realProvider();

    @Test
    void 시스템_프롬프트는_추측_금지와_마크다운_출력을_지시한다() {
        // when & then
        assertThat(provider.systemPrompt()).contains("마크다운").contains("추측");
    }

    @Test
    void 시스템_프롬프트는_페이지_상태_3종과_보수적_학습_내용_없음_기준을_지시하고_구분선은_요구하지_않는다() {
        // when
        String system = provider.systemPrompt();

        // then
        assertThat(system).contains("SUCCESS", "UNREADABLE", "NO_CONTENT");
        assertThat(system).contains("목차", "참고문헌", "애매하면");
        assertThat(system).doesNotContain("---");
    }

    @Test
    void 겹침_창은_첫_페이지를_전사하지_말라고_지시하고_첫_창은_전부_전사한다() {
        // when
        String overlapped = provider.userPrompt(true, 4);
        String first = provider.userPrompt(false, 5);

        // then
        assertThat(overlapped).contains("첫 페이지").contains("전사하지");
        assertThat(first).doesNotContain("전사하지");
    }

    @Test
    void 사용자_프롬프트는_창별_전사_대상_페이지_수를_최대_개수로_알린다() {
        // when
        String first = provider.userPrompt(false, 5);
        String overlapped = provider.userPrompt(true, 1);

        // then
        assertThat(first).contains("5장").contains("최대 5개").doesNotContain("{n}");
        assertThat(overlapped).contains("1장").contains("최대 1개").doesNotContain("{n}");
    }
}
