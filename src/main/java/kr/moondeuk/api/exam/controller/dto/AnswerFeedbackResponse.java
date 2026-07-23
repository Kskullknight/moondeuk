package kr.moondeuk.api.exam.controller.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import kr.moondeuk.api.exam.domain.AnswerFeedback;

public record AnswerFeedbackResponse(
        @Schema(description = "답을 기록한 문항(퀴즈) ID")
        String quizId,
        @Schema(description = "정답 여부")
        boolean correct,
        @Schema(description = "정답 보기")
        String correctChoice,
        @Schema(description = "이 제출로 시험이 자동 완료됐는지 — true면 결과 화면으로 전환")
        boolean examCompleted) {
    public static AnswerFeedbackResponse from(AnswerFeedback f) {
        return new AnswerFeedbackResponse(f.quizId(), f.correct(), f.correctChoice(), f.examCompleted());
    }
}
