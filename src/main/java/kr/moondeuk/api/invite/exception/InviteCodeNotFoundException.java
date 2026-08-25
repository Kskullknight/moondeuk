package kr.moondeuk.api.invite.exception;

public class InviteCodeNotFoundException extends RuntimeException {

    public InviteCodeNotFoundException(String code) {
        super("존재하지 않는 초대 코드입니다: " + code);
    }
}
