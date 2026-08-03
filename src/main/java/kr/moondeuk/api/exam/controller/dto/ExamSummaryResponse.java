package kr.moondeuk.api.exam.controller.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import kr.moondeuk.api.exam.domain.Exam;

import java.time.Instant;

public record ExamSummaryResponse(
        @Schema(description = "시험 ID")
        String id,
        @Schema(description = "시험 이름(폴더명 기반 자동 생성)")
        String name,
        @Schema(description = "출제에 사용한 폴더 수")
        int folderCount,
        @Schema(description = "마지막 활동 시각(생성·답안 제출·완료·다시 풀기 시 갱신)")
        Instant lastActivityAt,
        @Schema(description = "답안을 제출한 문항 수")
        int answeredCount,
        @Schema(description = "전체 문항 수")
        int totalCount,
        @Schema(description = "시험 상태", allowableValues = {"IN_PROGRESS", "COMPLETED"})
        String status) {
    public static ExamSummaryResponse from(Exam exam) {
        return new ExamSummaryResponse(exam.getId(), exam.getName(), exam.getFolderCount(),
                exam.getLastActivityAt(), exam.answeredCount(), exam.getQuestions().size(),
                exam.getStatus().name());
    }
}
