package kr.moondeuk.api.review.generation.exception;

public class ContentNotFoundException extends RuntimeException {

    public ContentNotFoundException(String contentId) {
        super("콘텐츠를 찾을 수 없습니다: " + contentId);
    }
}
