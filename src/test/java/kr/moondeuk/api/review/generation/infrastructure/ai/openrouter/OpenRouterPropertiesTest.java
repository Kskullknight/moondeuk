package kr.moondeuk.api.review.generation.infrastructure.ai.openrouter;

import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

// OpenRouter 설정(DEV-700) — OpenAiProperties 와 같은 뼈대에 업스트림 고정·PDF 파서 엔진이 더해진다.
class OpenRouterPropertiesTest {

    private static OpenRouterProperties defaults() {
        return new OpenRouterProperties("k", null, null, null, null, null, null, null, null, null);
    }

    @Nested
    class 기본값 {

        @Test
        void 주소는_OpenRouter_v1_이다() {
            // given
            OpenRouterProperties properties = defaults();

            // when
            String baseUrl = properties.baseUrl();

            // then
            assertThat(baseUrl).isEqualTo("https://openrouter.ai/api/v1");
        }

        @Test
        void 타임아웃과_출력_상한은_OpenAI_와_같다() {
            // given
            OpenRouterProperties properties = defaults();

            // when & then
            assertThat(properties.connectTimeout()).isEqualTo(Duration.ofSeconds(10));
            assertThat(properties.readTimeout()).isEqualTo(Duration.ofMinutes(3));
            assertThat(properties.maxOutputTokens()).isEqualTo(16384);
            assertThat(properties.maxConnections()).isEqualTo(16);
        }

        @Test
        void 업스트림은_OpenAI_하나로_고정하고_폴백은_끈다() {
            // given — Amazon Bedrock 엔드포인트는 PDF 파일 입력을 받지 않아 전사가 404 였다(2026-11-09 실호출). 오늘과 같은 벤더로
            OpenRouterProperties properties = defaults();

            // when & then
            assertThat(properties.upstreamOnly()).containsExactly("openai");
            assertThat(properties.allowFallbacks()).isFalse();
        }

        @Test
        void PDF_파서_엔진은_native_다() {
            // given
            OpenRouterProperties properties = defaults();

            // when
            String engine = properties.pdfEngine();

            // then
            assertThat(engine).isEqualTo("native");
        }

        @Test
        void 빈_reasoning_effort_는_null_로_정규화한다() {
            // given
            OpenRouterProperties properties = new OpenRouterProperties("k", null, null, null, null, "  ", null,
                    null, null, null);

            // when
            String effort = properties.reasoningEffort();

            // then
            assertThat(effort).isNull();
        }
    }

    @Nested
    class 지정값 {

        @Test
        void 업스트림_목록과_폴백_허용을_그대로_쓴다() {
            // given
            OpenRouterProperties properties = new OpenRouterProperties("k", null, null, null, null, null, null,
                    List.of("openai", "azure"), true, "native");

            // when & then
            assertThat(properties.upstreamOnly()).containsExactly("openai", "azure");
            assertThat(properties.allowFallbacks()).isTrue();
        }

        @Test
        void 빈_업스트림_목록은_빈_리스트로_둔다() {
            // given — 비우면 요청에 provider.only 를 싣지 않는다(OpenRouter 기본 라우팅)
            OpenRouterProperties properties = new OpenRouterProperties("k", null, null, null, null, null, null,
                    List.of(), null, null);

            // when
            List<String> only = properties.upstreamOnly();

            // then
            assertThat(only).isEmpty();
        }

        @Test
        void 빈_PDF_엔진은_null_로_정규화한다() {
            // given — null 이면 plugins 를 싣지 않는다(OpenRouter 가 네이티브→mistral-ocr 순으로 고른다)
            OpenRouterProperties properties = new OpenRouterProperties("k", null, null, null, null, null, null,
                    null, null, " ");

            // when
            String engine = properties.pdfEngine();

            // then
            assertThat(engine).isNull();
        }

        @Test
        void 연결수가_1_미만이면_거부한다() {
            // when & then
            assertThatThrownBy(() -> new OpenRouterProperties("k", null, null, null, null, null, 0, null, null, null))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("app.ai.openrouter.max-connections");
        }
    }

    @Nested
    class 설정_여부 {

        @Test
        void 키가_있으면_설정된_것이다() {
            // given
            OpenRouterProperties properties = defaults();

            // when & then
            assertThat(properties.isConfigured()).isTrue();
        }

        @Test
        void 키가_비거나_플레이스홀더_리터럴이면_미설정이다() {
            // given
            OpenRouterProperties blank = new OpenRouterProperties("", null, null, null, null, null, null, null, null, null);
            OpenRouterProperties literal = new OpenRouterProperties("${OPENROUTER_API_KEY}", null, null, null, null,
                    null, null, null, null, null);

            // when & then
            assertThat(blank.isConfigured()).isFalse();
            assertThat(literal.isConfigured()).isFalse();
        }
    }
}
