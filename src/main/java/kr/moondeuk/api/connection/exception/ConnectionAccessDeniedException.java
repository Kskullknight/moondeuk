package kr.moondeuk.api.connection.exception;

public class ConnectionAccessDeniedException extends RuntimeException {
    public ConnectionAccessDeniedException() {
        super("이 커넥션에 접근할 권한이 없습니다.");
    }
}
