package kr.moondeuk.api.review.generation.api.dto;

import kr.moondeuk.api.review.generation.application.dto.StackedGenerationResult;

import java.util.List;

// DEV-415 적층 실험 응답 — 생성 문항(세그먼트 합집합) + 단계별 관측 메타 + 경계 판정 기록 + 배분 결과
public record StackedGeneratePreviewResponse(
        int chunkCount,
        int segmentCount,
        List<QuizItem> quizzes,
        List<StepItem> steps,
        List<BoundaryItem> boundaries,
        List<SegmentItem> segments
) {

    public static StackedGeneratePreviewResponse from(StackedGenerationResult result) {
        return new StackedGeneratePreviewResponse(
                result.chunkCount(),
                result.segmentCount(),
                result.quizzes().stream()
                        .map(quiz -> new QuizItem(quiz.question(), quiz.answer(), quiz.choices()))
                        .toList(),
                result.steps().stream()
                        .map(step -> new StepItem(step.step(), step.segment(), step.modelId(),
                                step.inputTokens(), step.outputTokens(), step.durationMs(), step.summary()))
                        .toList(),
                result.boundaries().stream()
                        .map(decision -> new BoundaryItem(decision.chunkIndex(), decision.similarity(),
                                decision.baselineMean(), decision.threshold(), decision.boundary()))
                        .toList(),
                result.segments().stream()
                        .map(plan -> new SegmentItem(plan.segment(), plan.chunkStart(), plan.chunkEnd(),
                                plan.weight(), plan.reason(), plan.allocated(), plan.quizCount()))
                        .toList());
    }

    public record QuizItem(String question, String answer, List<String> choices) {
    }

    public record StepItem(int step, int segment, String modelId, int inputTokens, int outputTokens,
                           long durationMs, String summary) {
    }

    public record BoundaryItem(int chunkIndex, double similarity, Double baselineMean,
                               Double threshold, boolean boundary) {
    }

    public record SegmentItem(int segment, int chunkStart, int chunkEnd, int weight, String reason, int allocated,
                              int quizCount) {
    }
}
