package kr.moondeuk.api.review.generation.application.dto;

import kr.moondeuk.api.review.quiz.domain.QuizCommand;

import java.util.List;

// DEV-415 적층 실험 결과 — 비영속, 실험 엔드포인트 응답 전용.
public record StackedGenerationResult(
        int chunkCount,
        List<QuizCommand> quizzes,
        List<SummaryStep> steps
) {

    // 토큰 수는 휴리스틱 추정치 — 리포트의 비용·지연 분석 재료
    public record SummaryStep(
            int step,
            String modelId,
            int inputTokens,
            int outputTokens,
            long durationMs,
            String summary
    ) {
    }
}
