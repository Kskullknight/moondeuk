package kr.moondeuk.api.member.exception;

public class RestoreGracePeriodExpiredException extends RuntimeException {
    public RestoreGracePeriodExpiredException(String memberId) {
        super("복구 가능 기간이 초과되었습니다 " + memberId);
    }
}