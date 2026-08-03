package kr.moondeuk.api.connection.exception;

public class ConnectionSyncInProgressException extends RuntimeException {
    public ConnectionSyncInProgressException() {
        super("이미 페이지 수집이 진행 중입니다.");
    }
}
