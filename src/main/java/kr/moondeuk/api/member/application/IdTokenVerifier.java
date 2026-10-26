package kr.moondeuk.api.member.application;

import kr.moondeuk.api.member.application.dto.VerifiedIdToken;
import kr.moondeuk.api.member.domain.LoginProvider;

public interface IdTokenVerifier {

    LoginProvider provider();

    VerifiedIdToken verify(String idToken);

    // rawNonce: 클라이언트가 인가 요청 전에 만든 nonce 원문 — 애플 웹 로그인(DEV-677)만 쓴다.
    // nonce 를 다루지 않는 프로바이더는 원래 검증 그대로다.
    default VerifiedIdToken verify(String idToken, String rawNonce) {
        return verify(idToken);
    }
}
