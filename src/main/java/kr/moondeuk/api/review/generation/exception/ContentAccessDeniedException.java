package kr.moondeuk.api.review.generation.exception;

public class ContentAccessDeniedException extends RuntimeException {

    public ContentAccessDeniedException() {
        super("해당 콘텐츠에 접근할 권한이 없습니다.");
    }
}
