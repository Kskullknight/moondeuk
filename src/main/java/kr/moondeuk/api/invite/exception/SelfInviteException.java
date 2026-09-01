package kr.moondeuk.api.invite.exception;

public class SelfInviteException extends RuntimeException {

    public SelfInviteException() {
        super("자기 자신의 초대 코드는 사용할 수 없습니다.");
    }
}
