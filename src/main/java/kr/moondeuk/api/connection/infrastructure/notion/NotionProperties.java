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
    }
}
