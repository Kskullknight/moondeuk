package kr.moondeuk.api.review.generation.infrastructure.ai.openai;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

// OpenAI Responses API 설정 — 워크벤치·운영 생성 경로(DEV-590) 공용 벤더(모델 ID 접두사 openai:). 키가 비어 있어도 기동은 되고 호출 시점에 거부한다(운영 생성 모델이 openai: 면 OpenAiModelKeyCheck 가 기동을 거부).
@ConfigurationProperties(prefix = "app.ai.openai")
public record OpenAiProperties(
        String apiKey,
        String baseUrl,
        Duration connectTimeout,
        Duration readTimeout,
        Integer maxOutputTokens,
        String reasoningEffort,
        Integer maxConnections
) {

    public OpenAiProperties {
        baseUrl = baseUrl != null ? baseUrl : "https://api.openai.com/v1";
        // 연결 타임아웃 — 없으면 연결 대기가 무한이라 LlmConcurrencyLimiter 퍼밋을 쥔 채 멈춘다
        connectTimeout = connectTimeout != null ? connectTimeout : Duration.ofSeconds(10);
        readTimeout = readTimeout != null ? readTimeout : Duration.ofMinutes(3);
        // 구조화 생성 상한 — OpenAI 는 reasoning 토큰도 출력 상한에 포함되므로 Bedrock(8192)의 두 배
        maxOutputTokens = maxOutputTokens != null ? maxOutputTokens : 16384;
        // reasoning 모델의 추론 토큰 양 — 생성·요약 출력의 ~40% 가 reasoning 이라 지연이 2배였다. low 면 sol 생성 지연 절반(실측), 품질 차이는 워크벤치에서 비교.
        // 빈 값이면 요청에 싣지 않는다(모델 기본). 모델이 지원하는 값은 low·medium·high·xhigh·max (minimal 은 sol 미지원).
        reasoningEffort = reasoningEffort != null && !reasoningEffort.isBlank() ? reasoningEffort.strip() : null;
        // Apache HttpClient 풀 크기(총·경로별 동일, DEV-647) — HTTP/1.1 은 요청 하나가 연결 하나를 쥐므로 LLM_MAX_CONCURRENCY 이상이어야
        // 리미터가 아닌 풀에서 대기(pending)하지 않는다
        maxConnections = maxConnections != null ? maxConnections : 16;
        if (maxConnections < 1) {
            throw new IllegalArgumentException("app.ai.openai.max-connections 는 1 이상이어야 합니다: " + maxConnections);
        }
    }

    // 스프링은 못 찾은 플레이스홀더를 리터럴로 바인딩하므로 "${" 포함도 미설정으로 본다
    public boolean isConfigured() {
        return apiKey != null && !apiKey.isBlank() && !apiKey.contains("${");
    }
}
