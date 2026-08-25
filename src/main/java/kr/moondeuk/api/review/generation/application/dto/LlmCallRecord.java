package kr.moondeuk.api.review.generation.application.dto;

// LLM 호출 1건의 관측 기록 — 비용·지연 리포트 재료. 토큰 수는 휴리스틱 추정치.
// kind: summary | allocate | generate. segment는 세그먼트 단위 호출일 때만(1-base), 전역 배분은 null.
// modelId는 호출 측이 모델을 지정한 경우(요약)만 채우고 생성·배분(프로덕션 모델 고정)은 null.
public record LlmCallRecord(
        String kind,
        Integer segment,
        String modelId,
        int inputTokens,
        int outputTokens,
        long durationMs
) {
}
