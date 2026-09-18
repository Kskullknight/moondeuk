package kr.moondeuk.api.review.generation.infrastructure.ai;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

import kr.moondeuk.api.support.PdfTranscribePrompts;

class PdfTranscribePromptProviderTest {

    private final PdfTranscribePromptProvider provider = PdfTranscribePrompts.realProvider();

    @Test
    void 시스템_프롬프트는_추측_금지와_마크다운_출력을_지시한다() {
        assertThat(provider.systemPrompt()).contains("마크다운").contains("추측");
    }

    @Test
    void 겹침_창은_첫_페이지를_텍스트로_변환하지_말라고_지시하고_첫_창은_전부_텍스트로_변환한다() {
        assertThat(provider.userPrompt(true)).contains("첫 페이지").contains("전사하지");
        assertThat(provider.userPrompt(false)).doesNotContain("전사하지");
    }
}
