package kr.moondeuk.api.push.domain;

public record PushToken(String token, String memberId, PushPlatform platform, PushTokenKind kind) {
}
