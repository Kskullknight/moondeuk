package kr.moondeuk.api.member.exception;

public class InvalidIdTokenException extends RuntimeException {
    public InvalidIdTokenException(Throwable cause) {
        super("유효하지 않은 ID 토큰입니다.", cause);
    }

    public InvalidIdTokenException(String reason) {
        super("유효하지 않은 ID 토큰입니다: " + reason);
    }
}
