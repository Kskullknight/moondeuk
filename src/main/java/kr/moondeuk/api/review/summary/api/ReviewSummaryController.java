package kr.moondeuk.api.review.summary.api;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import kr.moondeuk.api.review.summary.api.dto.ReviewSummaryResponse;
import kr.moondeuk.api.review.summary.application.ReviewSummaryService;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "복습 요약", description = "홈 화면용 복습 요약(DEV-421)")
@RestController
@RequestMapping("/api/reviews")
@RequiredArgsConstructor
public class ReviewSummaryController {

    private final ReviewSummaryService reviewSummaryService;

    @Operation(summary = "복습 요약 조회",
            description = "오늘(KST) 복습 완료/전체 카운트, 이번 주(월~일) 일별 수행 여부, 연속 복습 일수를 반환한다. "
                    + "전체는 오늘 자정(KST) 전 due 카드(연체 포함)와 오늘 채점한 카드의 합집합이다.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "복습 요약", useReturnTypeSchema = true)
    })
    @GetMapping("/summary")
    public ReviewSummaryResponse summary(@AuthenticationPrincipal Jwt jwt) {
        return ReviewSummaryResponse.from(reviewSummaryService.summary(jwt.getSubject()));
    }
}
