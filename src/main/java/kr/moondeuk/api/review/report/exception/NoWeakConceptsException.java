package kr.moondeuk.api.review.report.exception;

// 다시 풀 약점 개념이 없다 — 409 NO_WEAK_CONCEPTS.
public class NoWeakConceptsException extends RuntimeException {
    public NoWeakConceptsException(String reportId) {
        super("재생성할 약점 개념이 없습니다: " + reportId);
    }
}
