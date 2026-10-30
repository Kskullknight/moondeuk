package kr.moondeuk.api.review.workbench.domain;

// 문항 하나의 규칙 위반 — source 는 누가 잡았는지(코드 검사 / LLM 판정), reason 은 사람이 읽을 한 줄 사유
public record Violation(QuizRule rule, Source source, String reason) {

    public enum Source { CODE, JUDGE }

    public Violation {
        if (rule == null || source == null) {
            throw new IllegalArgumentException("위반은 규칙과 출처가 있어야 한다");
        }
        reason = reason == null ? "" : reason.strip();
    }
}
