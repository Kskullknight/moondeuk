package kr.moondeuk.api.invite.exception;

public class RedeemWindowExpiredException extends RuntimeException {

    public RedeemWindowExpiredException() {
        super("초대 코드는 가입 후 24시간 이내에만 등록할 수 있습니다.");
    }
}
