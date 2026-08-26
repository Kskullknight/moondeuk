package kr.moondeuk.api.review.generation.application.dto;

import kr.moondeuk.api.review.quiz.domain.QuizCommand;

import java.util.List;

// DEV-415 적층 실험 결과 — 비영속, 실험 엔드포인트 응답 전용.
// quizzes는 세그먼트별 생성 결과의 합집합, boundaries는 경계 판정 전 기록(α 튜닝 실측 근거),
// segments는 배분 결과(세그먼트별 중요도·배분 수·생성 수) — 배분·생성 대응 관측용. calls는 배분·생성 LLM 호출 기록 (DEV-442).
public record StackedGenerationResult(
        int chunkCount,
        int segmentCount,
        List<QuizCommand> quizzes,
        List<SummaryStep> steps,
        List<BoundaryDecision> boundaries,
        List<SegmentPlan> segments,
        List<LlmCallRecord> calls
) {

    // 토큰 수는 휴리스틱 추정치 — 리포트의 비용·지연 분석 재료
    public record SummaryStep(
            int step,
            int segment,
            String modelId,
            int inputTokens,
            int outputTokens,
            long durationMs,
            String summary
    ) {
    }

    // 세그먼트별 중요도(weight 0~10·reason)와 코드가 배분한 문항 수(allocated), 실제 생성 수(quizCount — 절단 후).
    // chunkStart(포함)~chunkEnd(제외)는 0-base 청크 범위
    public record SegmentPlan(
            int segment,
            int chunkStart,
            int chunkEnd,
            int weight,
            String reason,
            int allocated,
            int quizCount
    ) {
    }

    // 청크 chunkIndex(0-base) 편입 전의 유사도 판정 기록. baselineMean·threshold는
    // 세그먼트 첫 유사도(기준선 미형성)면 null — 판정 없이 기준선에만 편입된 케이스.
    public record BoundaryDecision(
            int chunkIndex,
            double similarity,
            Double baselineMean,
            Double threshold,
            boolean boundary
    ) {
    }
}
