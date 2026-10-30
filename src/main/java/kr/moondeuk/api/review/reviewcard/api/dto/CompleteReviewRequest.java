package kr.moondeuk.api.review.reviewcard.api.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import kr.moondeuk.api.review.reviewlog.domain.Grade;
import kr.moondeuk.api.review.reviewlog.domain.ReviewSource;

public record CompleteReviewRequest(
        @Schema(description = "회상 성공도 평가(FSRS Rating)", example = "GOOD",
                allowableValues = {"AGAIN", "HARD", "GOOD", "EASY"})
        Grade grade,
        @Schema(description = "사용자가 고른 보기 원문(DEV-631 리포트용). 미전송·모르겠어요는 null",
                example = "오답 보기 텍스트")
        String selectedChoice,
        @Schema(description = "풀이가 일어난 곳(DEV-631 리포트용). 미전송은 null",
                allowableValues = {"LOCKSCREEN", "APP"})
        ReviewSource source) {
}
