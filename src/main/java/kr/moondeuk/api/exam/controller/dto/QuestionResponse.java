package kr.moondeuk.api.exam.controller.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import kr.moondeuk.api.exam.domain.ExamQuestion;

import java.util.List;

public record QuestionResponse(
        @Schema(description = "문항(퀴즈) ID — 답안 제출 시 quizId로 사용")
        String id,
        @Schema(description = "문제 텍스트")
        String question,
        @Schema(description = "보기 목록")
        List<String> choices,
        @Schema(description = "출처 참조(원본 콘텐츠 위치)")
        String sourceRef) {
    public static QuestionResponse from(ExamQuestion q) {
        return new QuestionResponse(q.getQuizId(), q.getQuestion(), q.getChoices(), q.getSourceRef());
    }
}
