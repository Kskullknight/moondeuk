package kr.moondeuk.api.member.exception;

public class MemberNotWithdrawnException extends RuntimeException {
    public MemberNotWithdrawnException(String memberId) {
        super("탈퇴한 회원이 아닙니다: " + memberId);
    }
}