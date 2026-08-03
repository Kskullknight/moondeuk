package kr.moondeuk.api.connection.exception;

public class ConnectionRevokedException extends RuntimeException {
    public ConnectionRevokedException() {
        super("노션 연결이 해제되었습니다. 다시 연동해 주세요.");
    }
}
