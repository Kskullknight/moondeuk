package kr.moondeuk.api.exam.controller.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import kr.moondeuk.api.exam.domain.ExamResult;

public record ExamResultResponse(
        @Schema(description = "시험 ID")
        String examId,
        @Schema(description = "시험 이름")
        String name,
        @Schema(description = "전체 문항 수")
        int totalCount,
        @Schema(description = "답안을 제출한 문항 수")
        int answeredCount,
        @Schema(description = "정답 수")
        int correctCount,
        @Schema(description = "오답 수(제출한 답안 중 오답만 — 미답 문항은 미포함)")
        int incorrectCount) {
    public static ExamResultResponse from(ExamResult r) {
        return new ExamResultResponse(r.examId(), r.name(), r.totalCount(),
                r.answeredCount(), r.correctCount(), r.incorrectCount());
    }
}
