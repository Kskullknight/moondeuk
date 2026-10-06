package kr.moondeuk.api.review.generation.exception;

// 생성 모델이 빈 배열·거절 안내만 돌려줌 — 입력은 있었으나 출제 불가 (DEV-598).
// 메시지는 잡 상태 API로 클라이언트에 그대로 노출된다 — 사용자 친화 문구 유지.
public class NotQuizzableSourceException extends RuntimeException {

    public NotQuizzableSourceException() {
        super("자료에서 문제로 만들 만한 내용을 찾지 못했습니다.");
    }
}
