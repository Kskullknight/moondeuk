package kr.moondeuk.api.review.generation.exception;

// 메시지는 잡 상태 API로 클라이언트에 그대로 노출된다 — 사용자 친화 문구 유지.
public class EmptyQuizSourceException extends RuntimeException {

    public EmptyQuizSourceException() {
        super("원본 자료에 콘텐츠가 없어 문제를 생성할 수 없습니다.");
    }
}
