package kr.moondeuk.api.exam.controller.dto;

import kr.moondeuk.api.exam.domain.Exam;

import java.time.Instant;

public record ExamSummaryResponse(String id, String name, int folderCount, Instant lastActivityAt,
                                  int answeredCount, int totalCount, String status) {
    public static ExamSummaryResponse from(Exam exam) {
        return new ExamSummaryResponse(exam.getId(), exam.getName(), exam.getFolderCount(),
                exam.getLastActivityAt(), exam.answeredCount(), exam.getQuestions().size(),
                exam.getStatus().name());
    }
}
