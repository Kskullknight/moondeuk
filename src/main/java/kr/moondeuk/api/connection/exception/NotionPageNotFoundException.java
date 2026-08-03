package kr.moondeuk.api.connection.exception;

public class NotionPageNotFoundException extends RuntimeException {
    public NotionPageNotFoundException(String notionPageId) {
        super("캐시에 없는 노션 페이지입니다: " + notionPageId);
    }
}
