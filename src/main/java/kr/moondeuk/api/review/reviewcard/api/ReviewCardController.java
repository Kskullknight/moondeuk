package kr.moondeuk.api.review.reviewcard.api;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import kr.moondeuk.api.review.reviewcard.api.dto.CompleteReviewRequest;
import kr.moondeuk.api.review.reviewcard.api.dto.FolderReviewCardsResponse;
import kr.moondeuk.api.review.reviewcard.application.ReviewCompletionService;
import kr.moondeuk.api.review.reviewcard.application.TodayReviewService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@Tag(name = "복습 카드", description = "복습 카드 조회(폴더별) 및 채점(문제풀이 완료)")
@RestController
@RequestMapping("/api/reviews/cards")
@RequiredArgsConstructor
public class ReviewCardController {

    private final ReviewCompletionService reviewCompletionService;
    private final TodayReviewService todayReviewService;

    @Operation(summary = "폴더별 복습 카드 조회",
            description = "선택한 폴더들에서 FSRS 복습 주기가 도래한(연체 포함) 카드만 due 오름차순으로 반환한다. "
                    + "없는 폴더·남의 폴더·빈 폴더는 조용히 걸러져 빈 목록이 된다.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "due 도래 복습 카드 목록", useReturnTypeSchema = true),
            @ApiResponse(responseCode = "400", description = "folderIds 누락")
    })
    @GetMapping
    public FolderReviewCardsResponse folderCards(@AuthenticationPrincipal Jwt jwt,
            @Parameter(description = "조회할 퀴즈 폴더 ID 목록(쉼표 구분)", required = true)
            @RequestParam List<String> folderIds) {
        return FolderReviewCardsResponse.from(todayReviewService.folderCards(jwt.getSubject(), folderIds));
    }

    @Operation(summary = "문제풀이 완료",
            description = "퀴즈를 grade로 채점해 FSRS로 다음 복습일을 갱신하고 복습 로그를 남긴다. due가 미래인 카드(이미 채점돼 다음 주기 대기 중)는 409로 거부한다.")
    @ApiResponses({
            @ApiResponse(responseCode = "204", description = "채점 완료"),
            @ApiResponse(responseCode = "403", description = "해당 복습 카드 소유자가 아님"),
            @ApiResponse(responseCode = "404", description = "복습 카드를 찾을 수 없음"),
            @ApiResponse(responseCode = "409", description = "비활성·삭제된 카드이거나 이미 채점돼 다음 주기를 기다리는 카드")
    })
    @PostMapping("/{quizId}/complete")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void complete(@AuthenticationPrincipal Jwt jwt,
                         @Parameter(description = "복습 카드가 붙은 퀴즈 ID", required = true) @PathVariable String quizId,
                         @RequestBody CompleteReviewRequest request) {
        reviewCompletionService.complete(jwt.getSubject(), quizId, request.grade());
    }
}
