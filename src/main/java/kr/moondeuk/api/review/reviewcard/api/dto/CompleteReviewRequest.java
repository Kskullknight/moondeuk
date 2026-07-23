package kr.moondeuk.api.review.reviewcard.api.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import kr.moondeuk.api.review.reviewlog.domain.Grade;

public record CompleteReviewRequest(
        @Schema(description = "회상 성공도 평가(FSRS Rating)", example = "GOOD",
                allowableValues = {"AGAIN", "HARD", "GOOD", "EASY"})
        Grade grade) {
}
