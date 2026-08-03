package kr.moondeuk.api.member.exception;

public class InvalidEmailException extends RuntimeException {
    public InvalidEmailException(String value) {
        super("유효하지 않은 이메일 형식입니다: " + value);
    }
}
