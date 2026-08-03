package kr.moondeuk.api.connection.exception;

public class ConnectionRequiredException extends RuntimeException {

    public ConnectionRequiredException() {
        super("노션 연결이 없습니다. 먼저 워크스페이스를 연결하세요.");
    }
}
