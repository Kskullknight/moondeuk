package kr.moondeuk.api.review.reviewcard.api;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import kr.moondeuk.api.review.reviewcard.api.dto.CompleteReviewRequest;
import kr.moondeuk.api.review.reviewcard.application.ReviewCompletionService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "복습 카드", description = "복습 카드 채점(문제풀이 완료)")
@RestController
@RequestMapping("/api/reviews/cards")
@RequiredArgsConstructor
public class ReviewCardController {

    private final ReviewCompletionService reviewCompletionService;

    @Operation(summary = "문제풀이 완료",
            description = "퀴즈를 grade로 채점해 FSRS로 다음 복습일을 갱신하고 복습 로그를 남긴다. due 도래 여부와 무관하게 채점할 수 있다.")
    @ApiResponses({
            @ApiResponse(responseCode = "204", description = "채점 완료"),
            @ApiResponse(responseCode = "403", description = "해당 복습 카드 소유자가 아님"),
            @ApiResponse(responseCode = "404", description = "복습 카드를 찾을 수 없음"),
            @ApiResponse(responseCode = "409", description = "비활성이거나 삭제된 복습 카드")
    })
    @PostMapping("/{quizId}/complete")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void complete(@AuthenticationPrincipal Jwt jwt,
                         @Parameter(description = "복습 카드가 붙은 퀴즈 ID", required = true) @PathVariable String quizId,
                         @RequestBody CompleteReviewRequest request) {
        reviewCompletionService.complete(jwt.getSubject(), quizId, request.grade());
    }
}
