package kr.moondeuk.api.review.generation.exception;

// 개념 추출 결과가 빔 — 클러스터 경로에서 출제 전에 멈춘다 (DEV-598).
// 메시지는 잡 상태 API로 클라이언트에 그대로 노출된다 — 사용자 친화 문구 유지.
public class ConceptExtractionEmptyException extends RuntimeException {

    public ConceptExtractionEmptyException() {
        super("자료에서 학습할 개념을 찾지 못했습니다.");
    }
}
