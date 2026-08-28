package kr.moondeuk.api.member.application;

import java.util.Optional;

// 애플 서버와의 토큰 교환·revoke — 탈퇴 시 Sign in with Apple 연결 해제용 (DEV-448)
public interface AppleAuthClient {

    Optional<String> exchangeRefreshToken(String authorizationCode);

    void revoke(String refreshToken);
}
