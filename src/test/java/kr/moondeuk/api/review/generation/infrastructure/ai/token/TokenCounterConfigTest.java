package kr.moondeuk.api.review.generation.infrastructure.ai.token;

import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.context.PropertyPlaceholderAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import software.amazon.awssdk.services.bedrockruntime.BedrockRuntimeClient;

import java.io.IOException;
import java.io.Reader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

class TokenCounterConfigTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(PropertyPlaceholderAutoConfiguration.class))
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
