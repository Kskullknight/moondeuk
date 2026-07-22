package kr.moondeuk.api.exam.controller.dto;

import kr.moondeuk.api.exam.domain.ExamResult;

public record ExamResultResponse(String examId, String name, int totalCount,
                                 int answeredCount, int correctCount, int incorrectCount) {
    public static ExamResultResponse from(ExamResult r) {
        return new ExamResultResponse(r.examId(), r.name(), r.totalCount(),
                r.answeredCount(), r.correctCount(), r.incorrectCount());
    }
}
