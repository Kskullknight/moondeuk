package kr.moondeuk.api.review.generation.api.dto;

import kr.moondeuk.api.review.generation.application.dto.StackedGenerationResult;

import java.util.List;

// DEV-415 적층 실험 응답 — 생성 문항 + 단계별 관측 메타(비용·지연 리포트 재료)
public record StackedGeneratePreviewResponse(
        int chunkCount,
        List<QuizItem> quizzes,
        List<StepItem> steps
) {

    public static StackedGeneratePreviewResponse from(StackedGenerationResult result) {
        return new StackedGeneratePreviewResponse(
                result.chunkCount(),
                result.quizzes().stream()
                        .map(quiz -> new QuizItem(quiz.question(), quiz.answer(), quiz.choices()))
                        .toList(),
                result.steps().stream()
                        .map(step -> new StepItem(step.step(), step.modelId(), step.inputTokens(),
                                step.outputTokens(), step.durationMs(), step.summary()))
                        .toList());
    }

    public record QuizItem(String question, String answer, List<String> choices) {
    }

    public record StepItem(int step, String modelId, int inputTokens, int outputTokens,
                           long durationMs, String summary) {
    }
}
