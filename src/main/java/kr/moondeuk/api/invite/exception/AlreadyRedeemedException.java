package kr.moondeuk.api.invite.exception;

public class AlreadyRedeemedException extends RuntimeException {

    public AlreadyRedeemedException() {
        super("이미 초대 코드를 사용한 계정입니다.");
    }
}
