package kr.moondeuk.api.connection.exception;

public class InvalidOauthStateException extends RuntimeException {
    public InvalidOauthStateException() {
        super("유효하지 않은 OAuth state입니다.");
    }
}
