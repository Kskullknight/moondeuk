package kr.moondeuk.api.member.application;

import java.util.Optional;

// 애플 서버와의 토큰 교환·revoke — 탈퇴 시 Sign in with Apple 연결 해제용 (DEV-448)
// clientId 는 토큰이 발급된 client_id(앱 번들 ID 또는 웹 서비스 ID, DEV-677) — null 이면 대표 번들 ID
public interface AppleAuthClient {

    Optional<String> exchangeRefreshToken(String authorizationCode, String clientId);

    void revoke(String refreshToken, String clientId);
}
