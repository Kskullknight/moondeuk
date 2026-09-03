package kr.moondeuk.api.invite.exception;

public class MutualInviteException extends RuntimeException {

    public MutualInviteException() {
        super("나를 초대한 회원의 초대 코드는 사용할 수 없습니다.");
    }
}
