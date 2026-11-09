package kr.moondeuk.api.review.generation.infrastructure.ai.openrouter;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.trace.Tracer;
import io.opentelemetry.sdk.testing.exporter.InMemorySpanExporter;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.data.SpanData;
import io.opentelemetry.sdk.trace.export.SimpleSpanProcessor;
import kr.moondeuk.api.content.domain.ImageDeliveryLimits;
import kr.moondeuk.api.review.generation.infrastructure.S3.S3ContentReader;
import kr.moondeuk.api.review.generation.infrastructure.S3.S3DocumentUrlSigner;
import kr.moondeuk.api.review.generation.infrastructure.ai.GenerationRetry;
import kr.moondeuk.api.review.generation.infrastructure.ai.LlmSpanMetadata;
import kr.moondeuk.api.review.generation.infrastructure.ai.QuizPromptProvider;
import kr.moondeuk.api.review.generation.infrastructure.ai.openai.OpenAiConfig;
import kr.moondeuk.api.review.generation.infrastructure.ai.openai.OpenAiLlmClient;
import kr.moondeuk.api.review.generation.infrastructure.ai.openai.OpenAiProperties;
import kr.moondeuk.api.review.quiz.domain.QuizCommand;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import java.io.IOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

// 실호출 스모크(DEV-700) — CI 에서는 돌지 않는다. OPENROUTER_SMOKE=true 와 OPENROUTER_API_KEY(비교용 OPENAI_API_KEY)를 주면
// 같은 입력을 openrouter:(OpenAI 업스트림 고정)·openai:(직접) 두 경로로 1회씩 보내 지연·토큰·태그를 표준 출력에 남긴다.
// 전사는 공개 PDF URL 을 서명 URL 자리에 넣어 file_url + file-parser native 경로를 실제 업스트림에서 확인한다.
@EnabledIfEnvironmentVariable(named = "OPENROUTER_SMOKE", matches = "true")
class OpenRouterRealCallSmokeTest {

    private static final String PUBLIC_PDF = "https://www.w3.org/WAI/ER/tests/xhtml/testfiles/resources/pdf/dummy.pdf";
    private static final String MARKDOWN = """
            # 운영체제 — 프로세스와 스레드
            프로세스는 실행 중인 프로그램이며 커널은 PCB(Process Control Block)에 상태·레지스터·스케줄링 정보를 저장한다.
            스레드는 프로세스 안의 실행 단위로 코드·데이터·힙을 공유하고 스택과 레지스터는 따로 가진다.
            문맥 교환(context switch)은 PCB 를 저장·복원하는 비용이 들며 스레드 간 교환이 프로세스 간 교환보다 싸다.
            """;
    private static final ImageDeliveryLimits LIMITS = new ImageDeliveryLimits(8000, 3_932_160L, 20);
    private static final GenerationRetry NO_RETRY = new GenerationRetry(0, Duration.ZERO, new SimpleMeterRegistry());
    private static final LlmSpanMetadata METADATA = new LlmSpanMetadata("langsmith.metadata.", Map.of("ls_provider", "amazon_bedrock"));

    private final InMemorySpanExporter spans = InMemorySpanExporter.create();
    private final Tracer tracer = SdkTracerProvider.builder()
            .addSpanProcessor(SimpleSpanProcessor.create(spans)).build().get("smoke");
    private final QuizPromptProvider prompts = mock(QuizPromptProvider.class);
    private final S3ContentReader s3 = mock(S3ContentReader.class);
    private final S3DocumentUrlSigner publicUrlSigner = url -> Optional.of(PUBLIC_PDF);

    private static final List<CloseableHttpClient> OPEN_AI_HTTP = new ArrayList<>();

    @AfterAll
    static void closeClients() throws IOException {
        OpenRouterTestRestClients.closeAll();
        for (CloseableHttpClient http : OPEN_AI_HTTP) {
            http.close();
        }
    }

    private OpenRouterOpenAIClient openRouter() {
        OpenRouterProperties p = new OpenRouterProperties(System.getenv("OPENROUTER_API_KEY"), null, null, null, null,
                "low", null, null, null, null);
        return new OpenRouterOpenAIClient(OpenRouterTestRestClients.create(p), p, prompts, s3, publicUrlSigner, tracer,
                METADATA, false, LIMITS, NO_RETRY);
    }

    // 비교용 OpenAI 직접 경로 — 운영과 같은 OpenAiConfig 조립(테스트 헬퍼는 openai 패키지 전용이라 여기서 직접 조립)
    private OpenAiLlmClient openAi() {
        OpenAiProperties p = new OpenAiProperties(System.getenv("OPENAI_API_KEY"), null, null, null, null, "low", null);
        OpenAiConfig config = new OpenAiConfig();
        CloseableHttpClient http = config.openAiHttpClient(config.openAiConnectionManager(p, 16), p, new SimpleMeterRegistry());
        OPEN_AI_HTTP.add(http);
        return new OpenAiLlmClient(config.openAiRestClient(http, p), p, prompts, s3, publicUrlSigner, tracer,
                METADATA, false, LIMITS, NO_RETRY);
    }

    private void report(String label, long ms, Object result) {
        SpanData span = spans.getFinishedSpanItems().get(spans.getFinishedSpanItems().size() - 1);
        var a = span.getAttributes();
        System.out.printf("%n[SMOKE] %s | %d ms | in=%s out=%s reasoning=%s | finish=%s | upstream_pinned=%s cost=%s gen=%s | result=%s%n",
                label, ms,
                a.get(AttributeKey.longKey("gen_ai.usage.input_tokens")),
                a.get(AttributeKey.longKey("gen_ai.usage.output_tokens")),
                a.get(AttributeKey.longKey("langsmith.metadata.reasoning_tokens")),
                a.get(AttributeKey.stringKey("gen_ai.response.finish_reasons")),
                a.get(AttributeKey.stringKey("langsmith.metadata.upstream_pinned")),
                a.get(AttributeKey.stringKey("langsmith.metadata.upstream_cost_usd")),
                a.get(AttributeKey.stringKey("langsmith.metadata.openrouter_generation_id")),
                String.valueOf(result).replace('\n', ' '));
    }

    @Test
    void 같은_마크다운으로_두_경로_생성을_비교한다() {
        // given
        when(prompts.systemPrompt()).thenReturn("너는 학습 자료로 복습 퀴즈를 만드는 보조자다. 자료에 있는 내용만으로 질문과 정답을 만든다.");
        when(prompts.userPrompt("")).thenReturn("위 자료로 복습 퀴즈를 만들어라.");

        // when
        long t0 = System.nanoTime();
        List<QuizCommand> viaRouter = openRouter().generateQuizCommandsFromMarkdown("openrouter:openai/gpt-6-luna", MARKDOWN, "정확히 3문제");
        report("generate openrouter:openai/gpt-6-luna", (System.nanoTime() - t0) / 1_000_000, viaRouter.size() + "문항");

        long t1 = System.nanoTime();
        List<QuizCommand> direct = openAi().generateQuizCommandsFromMarkdown("openai:gpt-6-luna", MARKDOWN, "정확히 3문제");
        report("generate openai:gpt-6-luna", (System.nanoTime() - t1) / 1_000_000, direct.size() + "문항");

        // then
        assertThat(viaRouter).isNotEmpty();
        assertThat(direct).isNotEmpty();
    }

    @Test
    void 공개_PDF_를_file_url_로_두_경로_전사를_비교한다() {
        // given — 서명 URL 자리에 공개 PDF. S3 는 호출되지 않는다
        String system = "PDF 의 각 쪽에 실제로 적힌 내용을 그대로 받아 적는다. 요약·보충하지 않는다.";
        String user = "쪽마다 state 와 content 를 채워라.";

        // when
        long t0 = System.nanoTime();
        String viaRouter = openRouter().transcribeDocument("openrouter:openai/gpt-6-luna", "https://s3/slices/dummy.pdf", system, user, 2048);
        report("transcribe openrouter:openai/gpt-6-luna", (System.nanoTime() - t0) / 1_000_000, viaRouter);

        long t1 = System.nanoTime();
        String direct = openAi().transcribeDocument("openai:gpt-6-luna", "https://s3/slices/dummy.pdf", system, user, 2048);
        report("transcribe openai:gpt-6-luna", (System.nanoTime() - t1) / 1_000_000, direct);

        // then
        assertThat(viaRouter).containsIgnoringCase("dummy");
        assertThat(direct).containsIgnoringCase("dummy");
    }
}
