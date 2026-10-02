package kr.moondeuk.api.review.generation.infrastructure.ai.token;

import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.context.PropertyPlaceholderAutoConfiguration;
import org.springframework.boot.convert.ApplicationConversionService;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import software.amazon.awssdk.services.bedrockruntime.BedrockRuntimeClient;
import software.amazon.awssdk.services.bedrockruntime.model.ContentBlock;
import software.amazon.awssdk.services.bedrockruntime.model.ConversationRole;
import software.amazon.awssdk.services.bedrockruntime.model.ConverseTokensRequest;
import software.amazon.awssdk.services.bedrockruntime.model.CountTokensRequest;
import software.amazon.awssdk.services.bedrockruntime.model.CountTokensResponse;
import software.amazon.awssdk.services.bedrockruntime.model.InternalServerException;
import software.amazon.awssdk.services.bedrockruntime.model.Message;

import java.io.IOException;
import java.io.Reader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class TokenCounterConfigTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(PropertyPlaceholderAutoConfiguration.class))
            // 순수 러너에는 Boot ConversionService가 없어 PT0.2S → Duration 변환이 실패한다
            .withInitializer(context -> context.getBeanFactory()
                    .setConversionService(ApplicationConversionService.getSharedInstance()))
            .withPropertyValues(
                    "app.ai.token-counter.retry.max-retries=2",
                    "app.ai.token-counter.retry.delay=PT0.2S")
            .withUserConfiguration(TokenCounterConfig.class);

    @Nested
    class provider_배선 {

        @Test
        void 기본값은_Bedrock_adapter_하나만_등록한다() {
            // given & when & then
            runner.withBean(BedrockRuntimeClient.class, () -> mock(BedrockRuntimeClient.class))
                    .run(context -> {
                        assertThat(context.getBeansOfType(ConverseTokenCounter.class)).hasSize(1);
                        assertThat(context.getBean(ConverseTokenCounter.class))
                                .isInstanceOf(BedrockConverseTokenCounter.class);
                    });
        }

        @Test
        void local이면_JTokkit_adapter_하나만_등록한다() {
            // given & when & then
            runner.withBean(BedrockRuntimeClient.class, () -> mock(BedrockRuntimeClient.class))
                    .withPropertyValues("app.ai.token-counter.provider=local")
                    .run(context -> {
                        assertThat(context.getBeansOfType(ConverseTokenCounter.class)).hasSize(1);
                        assertThat(context.getBean(ConverseTokenCounter.class))
                                .isInstanceOf(JtokkitConverseTokenCounter.class);
                    });
        }

        @Test
        void local이면_Bedrock_클라이언트_빈을_조회하지_않는다() {
            // given & when & then - BedrockRuntimeClient 빈이 없어도 local 배선은 성공해야 한다
            runner.withPropertyValues("app.ai.token-counter.provider=local")
                    .run(context -> {
                        assertThat(context).hasNotFailed();
                        assertThat(context.getBean(ConverseTokenCounter.class))
                                .isInstanceOf(JtokkitConverseTokenCounter.class);
                    });
        }

        @Test
        void 재시도_설정이_Bedrock_adapter에_전달된다() {
            // given - 재시도 1회·대기 0 으로 배선하고, 첫 호출은 500·두 번째는 성공
            BedrockRuntimeClient client = mock(BedrockRuntimeClient.class);
            when(client.countTokens(any(CountTokensRequest.class)))
                    .thenThrow(InternalServerException.builder().statusCode(500).message("try again").build())
                    .thenReturn(CountTokensResponse.builder().inputTokens(5).build());
            ConverseTokensRequest request = ConverseTokensRequest.builder()
                    .messages(Message.builder().role(ConversationRole.USER)
                            .content(ContentBlock.fromText("hi")).build())
                    .build();

            // when & then
            runner.withBean(BedrockRuntimeClient.class, () -> client)
                    .withPropertyValues(
                            "app.ai.token-counter.retry.max-retries=1",
                            "app.ai.token-counter.retry.delay=PT0S")
                    .run(context -> {
                        TokenCountResult result = context.getBean(ConverseTokenCounter.class)
                                .count("anthropic.claude-sonnet-4-6", request);
                        assertThat(result.textTokens()).isEqualTo(5);
                        verify(client, times(2)).countTokens(any(CountTokensRequest.class));
                    });
        }

        @Test
        void 알_수_없는_provider는_기동에_실패한다() {
            // given & when & then
            runner.withBean(BedrockRuntimeClient.class, () -> mock(BedrockRuntimeClient.class))
                    .withPropertyValues("app.ai.token-counter.provider=remote")
                    .run(context -> assertThat(context).hasFailed());
        }
    }

    @Nested
    class 운영_설정_잠금 {

        // 테스트용 application.properties가 main의 것을 통째로 대체하므로, 컨텍스트 기반 검증만으로는
        // 운영 키 오타를 잡지 못한다 — 운영 설정 파일을 직접 읽어 키와 기본값을 잠근다.
        @Test
        void 운영_설정_파일에_provider_키가_bedrock으로_선언되어_있다() {
            // given
            Properties properties = new Properties();
            Path path = Path.of("src/main/resources/application.properties");

            // when
            try (Reader reader = Files.newBufferedReader(path, StandardCharsets.UTF_8)) {
                properties.load(reader);
            } catch (IOException e) {
                throw new UncheckedIOException("운영 설정 파일을 읽지 못했습니다.", e);
            }

            // then
            assertThat(properties.getProperty("app.ai.token-counter.provider")).isEqualTo("bedrock");
        }
    }
}
