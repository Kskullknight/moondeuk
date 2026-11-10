package kr.moondeuk.api.review.generation.infrastructure.ai.openrouter;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;
import java.util.List;

// OpenRouter Responses API 설정(DEV-700) — 모델 ID 접두사 openrouter: 의 벤더. OpenAiProperties 와 같은 뼈대에
// 업스트림 고정(upstreamOnly·allowFallbacks)과 PDF 파서 엔진(pdfEngine)이 더해진다.
// 키가 비어 있어도 기동은 되고 호출 시점에 거부한다(운영 생성 모델이 openrouter: 면 OpenRouterModelKeyCheck 가 기동을 거부).
@ConfigurationProperties(prefix = "app.ai.openrouter")
public record OpenRouterProperties(
        String apiKey,
        String baseUrl,
        Duration connectTimeout,
        Duration readTimeout,
        Integer maxOutputTokens,
        String reasoningEffort,
        Integer maxConnections,
        List<String> upstreamOnly,
        Boolean allowFallbacks,
        String pdfEngine
) {

    public OpenRouterProperties {
        baseUrl = baseUrl != null ? baseUrl : "https://openrouter.ai/api/v1";
        // 연결 타임아웃 — 없으면 연결 대기가 무한이라 LlmConcurrencyLimiter 퍼밋을 쥔 채 멈춘다
        connectTimeout = connectTimeout != null ? connectTimeout : Duration.ofSeconds(10);
        readTimeout = readTimeout != null ? readTimeout : Duration.ofMinutes(3);
        // 구조화 생성 상한 — reasoning 토큰이 출력 상한에 포함되므로 Bedrock(8192)의 두 배(OpenAI 와 같음)
        maxOutputTokens = maxOutputTokens != null ? maxOutputTokens : 16384;
        // 빈 값이면 요청에 싣지 않는다(모델 기본)
        reasoningEffort = reasoningEffort != null && !reasoningEffort.isBlank() ? reasoningEffort.strip() : null;
        // Apache HttpClient 풀 크기 — HTTP/1.1 은 요청 하나가 연결 하나를 쥐므로 LLM_MAX_CONCURRENCY 이상이어야 한다(DEV-647)
        maxConnections = maxConnections != null ? maxConnections : 16;
        if (maxConnections < 1) {
            throw new IllegalArgumentException("app.ai.openrouter.max-connections 는 1 이상이어야 합니다: " + maxConnections);
        }
        // 업스트림(실제로 모델을 서빙하는 쪽) 고정 — 기본은 표준 풀의 OpenAI 하나(오늘과 같은 벤더). 같은 openai/gpt-6-luna 라도 업스트림이
        // 다르면 지연·지원 파라미터·데이터 정책이 달라서 하나로 못 박는다. Amazon Bedrock 엔드포인트는 PDF 파일 입력을 받지 않아
        // 전사가 404 로 거절된다(2026-11-09 실호출). 비우면 provider.only 를 싣지 않는다(OpenRouter 기본 라우팅).
        upstreamOnly = upstreamOnly != null
                ? upstreamOnly.stream().map(String::strip).filter(s -> !s.isEmpty()).toList()
                : List.of("openai");
        // 고정한 업스트림이 죽으면 바로 실패한다 — 폴백 개방은 보류(2026-11-09 결정)
        allowFallbacks = allowFallbacks != null ? allowFallbacks : Boolean.FALSE;
        // PDF 파서 엔진 — 미지정이면 OpenRouter 가 네이티브 불가 시 mistral-ocr(텍스트 추출)로 조용히 바꾼다. 전사는 모델이 쪽을
        // 직접 봐야 하므로 native 로 못 박아 안 되면 오류가 나게 한다. 빈 값이면 plugins 를 싣지 않는다.
        if (pdfEngine == null) {
            pdfEngine = "native";
        } else {
            pdfEngine = pdfEngine.isBlank() ? null : pdfEngine.strip();
        }
    }

    // 스프링은 못 찾은 플레이스홀더를 리터럴로 바인딩하므로 "${" 포함도 미설정으로 본다
    public boolean isConfigured() {
        return apiKey != null && !apiKey.isBlank() && !apiKey.contains("${");
    }
}
