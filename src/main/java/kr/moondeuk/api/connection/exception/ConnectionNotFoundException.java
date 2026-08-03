package kr.moondeuk.api.connection.exception;

public class ConnectionNotFoundException extends RuntimeException {
    public ConnectionNotFoundException(String connectionId) {
        super("존재하지 않는 커넥션입니다: " + connectionId);
    }
}
