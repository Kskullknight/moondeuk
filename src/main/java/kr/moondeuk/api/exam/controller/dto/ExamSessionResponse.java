package kr.moondeuk.api.exam.controller.dto;

import kr.moondeuk.api.exam.domain.Exam;

import java.util.List;

public record ExamSessionResponse(String id, String name, List<QuestionResponse> questions, int answeredCount) {
    public static ExamSessionResponse from(Exam exam) {
        return new ExamSessionResponse(exam.getId(), exam.getName(),
                exam.getQuestions().stream().map(QuestionResponse::from).toList(),
                exam.answeredCount());
    }
}
