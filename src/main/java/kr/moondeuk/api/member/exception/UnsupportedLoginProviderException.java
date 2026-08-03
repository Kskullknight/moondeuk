package kr.moondeuk.api.member.exception;

import kr.moondeuk.api.member.domain.LoginProvider;

public class UnsupportedLoginProviderException extends RuntimeException {
    public UnsupportedLoginProviderException(LoginProvider provider) {
        super("지원하지 않는 로그인 프로바이더입니다: " + provider);
    }
}
