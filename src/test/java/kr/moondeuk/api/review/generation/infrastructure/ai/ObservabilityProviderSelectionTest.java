package kr.moondeuk.api.review.generation.infrastructure.ai;

import io.opentelemetry.api.trace.Tracer;
import org.junit.jupiter.api.Test;
import org.springframework.boot.convert.ApplicationConversionService;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * app.observability.provider 값에 따라 LangSmith/Langfuse 트레이싱 구성이
 * 정확히 하나만 활성화되는지 검증한다 (DEV-457).
 * 통합 테스트 컨텍스트는 langsmith 고정이라 전환 검증은 여기서만 다룬다.
 */
class ObservabilityProviderSelectionTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            // 순수 러너에는 Boot ConversionService가 없어 PT5S → Duration 변환이 실패한다
            .withInitializer(context -> context.getBeanFactory()
                    .setConversionService(ApplicationConversionService.getSharedInstance()))
            .withUserConfiguration(LangSmithTracingConfig.class, LangfuseTracingConfig.class)
            .withPropertyValues(
                    "app.observability.langsmith.enabled=false",
                    "app.observability.langsmith.endpoint=http://localhost:4318/v1/traces",
                    "app.observability.langsmith.api-key=test-langsmith-key",
                    "app.observability.langsmith.project=test-project",
                    "app.observability.langsmith.export-schedule-delay=PT5S",
                    "app.observability.langfuse.enabled=false",
                    "app.observability.langfuse.endpoint=http://localhost:4318/api/public/otel/v1/traces",
                    "app.observability.langfuse.public-key=pk-lf-test",
                    "app.observability.langfuse.secret-key=sk-lf-test",
                    "app.observability.langfuse.export-schedule-delay=PT5S");

    @Test
    void provider가_langsmith면_LangSmith_구성만_활성화된다() {
        // given
        ApplicationContextRunner langsmith =
                runner.withPropertyValues("app.observability.provider=langsmith");

        // when & then
        langsmith.run(context -> {
            assertThat(context).hasSingleBean(Tracer.class);
            assertThat(context).hasSingleBean(LangSmithTracingConfig.class);
            assertThat(context).doesNotHaveBean(LangfuseTracingConfig.class);
        });
    }

    @Test
    void provider가_langfuse면_Langfuse_구성만_활성화된다() {
        // given
        ApplicationContextRunner langfuse =
                runner.withPropertyValues("app.observability.provider=langfuse");

        // when & then
        langfuse.run(context -> {
            assertThat(context).hasSingleBean(Tracer.class);
            assertThat(context).hasSingleBean(LangfuseTracingConfig.class);
            assertThat(context).doesNotHaveBean(LangSmithTracingConfig.class);
        });
    }

    @Test
    void provider가_없으면_어느_구성도_활성화되지_않는다() {
        // when & then — 침묵 폴백 없음: 기본값은 properties 파일의 provider 키가 책임진다
        runner.run(context -> {
            assertThat(context).doesNotHaveBean(Tracer.class);
            assertThat(context).doesNotHaveBean(LangSmithTracingConfig.class);
            assertThat(context).doesNotHaveBean(LangfuseTracingConfig.class);
        });
    }
}
