package kr.moondeuk.api.content.exception;

public class EmptyNotionPageException extends RuntimeException {

    public EmptyNotionPageException(String notionPageId) {
        super("노션 페이지에 학습할 콘텐츠가 없습니다. pageId=" + notionPageId);
    }
}
