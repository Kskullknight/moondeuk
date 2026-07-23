package kr.moondeuk.api.exam.controller.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import kr.moondeuk.api.exam.domain.Exam;

import java.util.List;

public record ExamReviewResponse(
        @Schema(description = "시험 ID")
        String examId,
        @Schema(description = "시험 이름")
        String name,
        @Schema(description = "문항별 복습 상세(내 선택·정오·정답 포함)")
        List<QuestionResponse> questions) {
    public static ExamReviewResponse from(Exam exam) {
        return new ExamReviewResponse(exam.getId(), exam.getName(),
                exam.getQuestions().stream().map(QuestionResponse::from).toList());
    }
}
