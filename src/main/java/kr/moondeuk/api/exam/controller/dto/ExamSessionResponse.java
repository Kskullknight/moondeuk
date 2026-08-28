package kr.moondeuk.api.exam.controller.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import kr.moondeuk.api.exam.domain.Exam;
import kr.moondeuk.api.exam.domain.ExamStatus;

import java.util.List;

public record ExamSessionResponse(
        @Schema(description = "시험 ID")
        String id,
        @Schema(description = "시험 이름(폴더명 기반 자동 생성)")
        String name,
        @Schema(description = "셔플된 순서의 문제 목록")
        List<QuestionResponse> questions,
        @Schema(description = "답안을 제출한 문항 수")
        int answeredCount,
        @Schema(description = "시험 상태(IN_PROGRESS/COMPLETED) — 클라이언트가 문항 답안 유무로 완료를 추론하지 않게 서버 정본을 싣는다")
        ExamStatus status) {
    public static ExamSessionResponse from(Exam exam) {
        return new ExamSessionResponse(exam.getId(), exam.getName(),
                exam.getQuestions().stream().map(QuestionResponse::from).toList(),
                exam.answeredCount(), exam.getStatus());
    }
}
