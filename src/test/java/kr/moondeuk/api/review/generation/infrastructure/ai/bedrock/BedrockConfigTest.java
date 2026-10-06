package kr.moondeuk.api.review.generation.infrastructure.ai.bedrock;

import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.services.bedrockruntime.BedrockRuntimeClient;

import java.net.URI;
import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;

class BedrockConfigTest {

    @Nested
    class 베드락_클라이언트_설정 {

        @Test
        void 재시도_전략의_최대_시도_횟수를_설정값으로_지정한다() {
            // given
            BedrockConfig config = new BedrockConfig();

            // when
            BedrockRuntimeClient client =
                    config.bedrockRuntimeClient("us-east-1", "", Duration.ofMinutes(10), 1, 64, Duration.ofMinutes(2));

            // then
            assertThat(client.serviceClientConfiguration().overrideConfiguration().retryStrategy())
                    .hasValueSatisfying(strategy -> assertThat(strategy.maxAttempts()).isEqualTo(1));
        }

        @Test
        void 호출_타임아웃을_설정값으로_지정한다() {
            // given
            BedrockConfig config = new BedrockConfig();

            // when
            BedrockRuntimeClient client =
                    config.bedrockRuntimeClient("us-east-1", "", Duration.ofMinutes(7), 1, 64, Duration.ofMinutes(2));

            // then
            assertThat(client.serviceClientConfiguration().overrideConfiguration().apiCallTimeout())
                    .hasValue(Duration.ofMinutes(7));
        }

        @Test
        void 접속_주소를_설정하면_그_주소로_요청한다() {
            // given
            BedrockConfig config = new BedrockConfig();

            // when
            BedrockRuntimeClient client = config.bedrockRuntimeClient("us-east-1", "http://10.0.0.5:8080",
                    Duration.ofMinutes(3), 1, 64, Duration.ofMinutes(2));

            // then
            assertThat(client.serviceClientConfiguration().endpointOverride())
                    .hasValue(URI.create("http://10.0.0.5:8080"));
        }

        @Test
        void 접속_주소가_비어_있으면_SDK_기본_주소를_쓴다() {
            // given
            BedrockConfig config = new BedrockConfig();

            // when
            BedrockRuntimeClient client = config.bedrockRuntimeClient("us-east-1", " ",
                    Duration.ofMinutes(3), 1, 64, Duration.ofMinutes(2));

            // then
            assertThat(client.serviceClientConfiguration().endpointOverride()).isEmpty();
        }
    }
}
