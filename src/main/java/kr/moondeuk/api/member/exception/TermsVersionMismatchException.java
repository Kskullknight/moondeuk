package kr.moondeuk.api.member.exception;

import lombok.Getter;

@Getter
public class TermsVersionMismatchException extends RuntimeException {

    private final String currentVersion;

    public TermsVersionMismatchException(String requestedVersion, String currentVersion) {
        super("약관 버전이 일치하지 않습니다. 요청: " + requestedVersion + ", 현재: " + currentVersion);
        this.currentVersion = currentVersion;
    }
}
