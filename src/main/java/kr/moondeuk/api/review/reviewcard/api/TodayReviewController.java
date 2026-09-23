package kr.moondeuk.api.review.reviewcard.api;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import kr.moondeuk.api.review.reviewcard.api.dto.PracticeReviewResponse;
import kr.moondeuk.api.review.reviewcard.api.dto.TodayReviewResponse;
import kr.moondeuk.api.review.reviewcard.application.TodayReviewService;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "오늘의 복습", description = "FSRS 복습 대기열 조회")
@RestController
@RequestMapping("/api/reviews")
@RequiredArgsConstructor
public class TodayReviewController {

    private final TodayReviewService todayReviewService;

    @Operation(summary = "오늘의 복습 조회",
            description = "모레 0시(KST) 전에 풀어야 하는 복습 카드를 due 오름차순 평면 리스트로 반환한다. 연체(지난 due) 카드도 포함된다.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "연체 포함 오늘·내일 복습 카드 목록", useReturnTypeSchema = true)
    })
    @GetMapping("/today")
    public TodayReviewResponse today(@AuthenticationPrincipal Jwt jwt) {
        return TodayReviewResponse.from(todayReviewService.today(jwt.getSubject()));
    }

    @Operation(summary = "반복 모드 연습 큐 조회",
            description = "복습 주기(due)와 무관하게 회원의 활성 복습 카드 전부를 무작위 순서로 반환한다(limit 상한). "
                    + "잠금화면 반복 모드 전용 — 이 큐의 풀이는 채점 API 로 보내지 않는다(FSRS 미반영).")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "무작위 순서의 활성 복습 카드 목록", useReturnTypeSchema = true)
    })
    @GetMapping("/practice")
    public PracticeReviewResponse practice(@AuthenticationPrincipal Jwt jwt,
            @Parameter(description = "최대 개수(기본 300, 상한 500)")
            @RequestParam(defaultValue = TodayReviewService.PRACTICE_DEFAULT_LIMIT) int limit) {
        return PracticeReviewResponse.from(todayReviewService.practice(jwt.getSubject(), limit));
    }
}
