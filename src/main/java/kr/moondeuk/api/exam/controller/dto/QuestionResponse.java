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
        String sourceRef,
        @Schema(description = "내가 고른 보기 — 미답 문항이면 null")
        String selectedChoice,
        @Schema(description = "정답 여부 — 답한 문항만, 미답이면 null")
        Boolean correct,
        @Schema(description = "정답 보기 — 답한 문항만 노출, 미답이면 null(정답 은닉)")
        String correctChoice) {
    public static QuestionResponse from(ExamQuestion q) {
        if (!q.isAnswered()) {
            return new QuestionResponse(q.getQuizId(), q.getQuestion(), q.getChoices(), q.getSourceRef(),
                    null, null, null);
        }
        return new QuestionResponse(q.getQuizId(), q.getQuestion(), q.getChoices(), q.getSourceRef(),
                q.getSelectedChoice(), q.isCorrect(), q.getAnswer());
    }
}
