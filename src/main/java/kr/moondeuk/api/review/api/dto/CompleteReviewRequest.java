package kr.moondeuk.api.review.api.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import kr.moondeuk.api.review.domain.Grade;

public record CompleteReviewRequest(
        @Schema(description = "회상 성공도 평가(FSRS Rating)", example = "GOOD",
                allowableValues = {"AGAIN", "HARD", "GOOD", "EASY"})
        Grade grade) {
}
