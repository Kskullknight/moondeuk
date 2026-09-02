package kr.moondeuk.api.member.exception;

import lombok.Getter;

@Getter
public class TermsAgreementRequiredException extends RuntimeException {

    private final String currentVersion;

    public TermsAgreementRequiredException(String currentVersion) {
        super("가입하려면 현재 약관(" + currentVersion + ")에 동의해야 합니다.");
        this.currentVersion = currentVersion;
    }
}
