package kr.moondeuk.api.connection.exception;

public class NotionPageNotFoundException extends RuntimeException {
    public NotionPageNotFoundException(String notionPageId) {
        super("노션에서 찾을 수 없는 페이지입니다: " + notionPageId);
    }
}
