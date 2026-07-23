package kr.moondeuk.api.exam.controller.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import kr.moondeuk.api.exam.domain.Exam;

import java.util.List;

public record ExamSessionResponse(
        @Schema(description = "시험 ID")
        String id,
        @Schema(description = "시험 이름(폴더명 기반 자동 생성)")
        String name,
        @Schema(description = "셔플된 순서의 문제 목록")
        List<QuestionResponse> questions,
        @Schema(description = "답안을 제출한 문항 수")
        int answeredCount) {
    public static ExamSessionResponse from(Exam exam) {
        return new ExamSessionResponse(exam.getId(), exam.getName(),
                exam.getQuestions().stream().map(QuestionResponse::from).toList(),
                exam.answeredCount());
    }
}
