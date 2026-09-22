package kr.moondeuk.api.credit.application;

public class MemberNotFoundException extends RuntimeException {
    public MemberNotFoundException(String memberId) {
        super("대상 회원을 찾을 수 없습니다: " + memberId);
    }
}
