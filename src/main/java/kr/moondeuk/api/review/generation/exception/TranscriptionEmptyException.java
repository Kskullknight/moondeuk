package kr.moondeuk.api.review.generation.exception;

// 모든 창의 전사 결과가 빔 — 손글씨·저화질 스캔 등 (DEV-598).
// 메시지는 잡 상태 API로 클라이언트에 그대로 노출된다 — 사용자 친화 문구 유지.
public class TranscriptionEmptyException extends RuntimeException {

    public TranscriptionEmptyException() {
        super("자료의 글자를 읽을 수 없어 문제를 생성할 수 없습니다.");
    }
}
