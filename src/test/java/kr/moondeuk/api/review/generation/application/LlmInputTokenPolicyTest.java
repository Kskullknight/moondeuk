package kr.moondeuk.api.review.generation.application;

import kr.moondeuk.api.content.domain.Content;
import kr.moondeuk.api.review.generation.application.dto.TokenCountPreview;
import kr.moondeuk.api.review.generation.exception.LlmInputTokenLimitExceededException;
import kr.moondeuk.api.review.generation.exception.TokenCountException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class LlmInputTokenPolicyTest {

    private static final String FILE = "file-1";
    private static final String MODEL = "us.anthropic.claude-sonnet-4-5-20250929-v1:0";
    private static final int LIMIT = 100_000;

    private TokenCountPreviewService previewService;
    private Content content;
    private LlmInputTokenPolicy policy;

    @BeforeEach
    void setUp() {
        previewService = mock(TokenCountPreviewService.class);
        content = mock(Content.class);
        when(content.getId()).thenReturn(FILE);
        policy = new LlmInputTokenPolicy(previewService, LIMIT);
    }

    @Nested
    class 입력_토큰_검사 {

        @Test
        void 총_토큰이_상한과_같으면_통과한다() {
            // given — 텍스트+이미지 합이 정확히 상한
            when(previewService.countGenerationInput(content))
                    .thenReturn(new TokenCountPreview(MODEL, LIMIT - 10, 10));

            // when & then
            assertThatCode(() -> policy.check(content)).doesNotThrowAnyException();
        }

        @Test
        void 총_토큰이_상한보다_1_크면_파일_정보와_함께_거부한다() {
            // given
            when(previewService.countGenerationInput(content))
                    .thenReturn(new TokenCountPreview(MODEL, LIMIT - 9, 10));

            // when & then
            assertThatThrownBy(() -> policy.check(content))
                    .isInstanceOfSatisfying(LlmInputTokenLimitExceededException.class, e -> {
                        assertThat(e.fileId()).isEqualTo(FILE);
                        assertThat(e.actualTokens()).isEqualTo(LIMIT + 1);
                        assertThat(e.limitTokens()).isEqualTo(LIMIT);
                    });
        }

        @Test
        void 계산_실패는_삼키지_않고_그대로_전파한다() {
            // given — fail-closed: 계산 못 하면 생성도 못 한다
            when(previewService.countGenerationInput(content)).thenThrow(
                    new TokenCountException(TokenCountException.FailureType.PROVIDER_FAILURE, "provider 장애"));

            // when & then
            assertThatThrownBy(() -> policy.check(content)).isInstanceOf(TokenCountException.class);
        }

        @Test
        void 상한값을_그대로_노출한다() {
            // when & then
            assertThat(policy.maxInputTokens()).isEqualTo(LIMIT);
        }
    }

    @Nested
    class 설정값_검증 {

        @Test
        void 상한이_0이면_생성_시_예외를_던진다() {
            // when & then
            assertThatThrownBy(() -> new LlmInputTokenPolicy(previewService, 0))
                    .isInstanceOf(IllegalArgumentException.class);
        }

        @Test
        void 상한이_음수면_생성_시_예외를_던진다() {
            // when & then
            assertThatThrownBy(() -> new LlmInputTokenPolicy(previewService, -1))
                    .isInstanceOf(IllegalArgumentException.class);
        }
    }
}
