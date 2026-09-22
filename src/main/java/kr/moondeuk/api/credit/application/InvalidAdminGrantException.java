package kr.moondeuk.api.credit.application;

public class InvalidAdminGrantException extends RuntimeException {
    public InvalidAdminGrantException(String message) {
        super(message);
    }
}
