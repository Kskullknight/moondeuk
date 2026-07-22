package kr.moondeuk.api.exam.controller.dto;

import kr.moondeuk.api.exam.domain.ExamQuestion;

import java.util.List;

public record QuestionResponse(String id, String question, List<String> choices, String sourceRef) {
    public static QuestionResponse from(ExamQuestion q) {
        return new QuestionResponse(q.getQuizId(), q.getQuestion(), q.getChoices(), q.getSourceRef());
    }
}
