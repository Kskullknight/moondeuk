package kr.moondeuk.api.connection.exception;

public class NotionUnauthorizedException extends RuntimeException {
    public NotionUnauthorizedException() {
        super("노션 API 인증에 실패했습니다. 연결이 해제된 것 같습니다.");
    }
}
