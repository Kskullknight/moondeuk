package kr.moondeuk.api.connection.infrastructure.notion;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

@ConfigurationProperties(prefix = "app.connection.notion")
public record NotionProperties(
        String clientId,
        String clientSecret,
        String redirectUri,
        String apiVersion,
        String baseUrl,
        String appCallbackUrl,
        Duration stateTtl,
        String stateSecret,
        Boolean includeTranscript
) {

    public NotionProperties {
        apiVersion = apiVersion != null ? apiVersion : "2026-03-11";
        baseUrl = baseUrl != null ? baseUrl : "https://api.notion.com";
        appCallbackUrl = appCallbackUrl != null ? appCallbackUrl : "moondeuk://connections/notion";
        stateTtl = stateTtl != null ? stateTtl : Duration.ofMinutes(10);
        // 미팅 노트 녹취록은 잡음이 커 기본은 끈다 — 켜고 끄는 판단은 배포 환경에 맡긴다
        includeTranscript = includeTranscript != null ? includeTranscript : Boolean.FALSE;
        requireStateSecret(stateSecret);
    }

    // state 서명키는 기본값을 둘 수 없다. 스프링은 값을 못 찾은 플레이스홀더를 예외 없이
    // 리터럴 문자열 그대로 바인딩하므로, 환경변수를 빠뜨려도 앱은 정상 기동하고 누구나 아는
    // 문자열이 HMAC 키가 된다(= OAuth state 위조 가능). 그래서 기동 단계에서 끊는다.
    private static void requireStateSecret(String stateSecret) {
        if (stateSecret == null || stateSecret.isBlank() || stateSecret.contains("${")) {
            throw new IllegalStateException(
                    "app.connection.notion.state-secret 이 설정되지 않았습니다."
                            + " 환경변수 NOTION_STATE_SECRET 에 32바이트 이상의 임의 값을 주입하세요.");
        }
    }
}
