package kr.moondeuk.api.credit.application;

public class AdminAccessDeniedException extends RuntimeException {
    public AdminAccessDeniedException(String subject) {
        super("관리자 권한이 없습니다: " + subject);
    }
}
