package kr.moondeuk.api.review.generation.infrastructure.ai.openai;

import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class OpenAiPropertiesTest {

    private static OpenAiProperties withMaxConnections(Integer maxConnections) {
        return new OpenAiProperties("k", null, Duration.ofSeconds(10), Duration.ofMinutes(3), 16384, "low",
                maxConnections);
    }

    // Apache HttpClient 풀 크기(DEV-647) — HTTP/1.1 은 요청 하나가 연결 하나를 쥐므로 LLM_MAX_CONCURRENCY 이상이어야 한다
    @Nested
    class 최대_연결수 {

        @Test
        void 기본값은_16이다() {
            // given
            Integer unset = null;

            // when
            OpenAiProperties properties = withMaxConnections(unset);

            // then
            assertThat(properties.maxConnections()).isEqualTo(16);
        }

        @Test
        void 지정값을_그대로_쓴다() {
            // given
            int configured = 24;

            // when
            OpenAiProperties properties = withMaxConnections(configured);

            // then
            assertThat(properties.maxConnections()).isEqualTo(24);
        }

        @Test
        void 연결수_1은_허용한다() {
            // given
            int smallest = 1;

            // when
            OpenAiProperties properties = withMaxConnections(smallest);

            // then
            assertThat(properties.maxConnections()).isEqualTo(1);
        }

        @Test
        void 연결수가_1_미만이면_거부한다() {
            // when & then
            assertThatThrownBy(() -> withMaxConnections(0))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("max-connections");
        }
    }
}
