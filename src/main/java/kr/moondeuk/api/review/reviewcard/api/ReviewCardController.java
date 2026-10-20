package kr.moondeuk.api.review.reviewcard.api;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import kr.moondeuk.api.push.application.PushRescheduler;
import kr.moondeuk.api.review.report.application.FolderReportTracker;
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
    private final PushRescheduler pushRescheduler;
    private final FolderReportTracker folderReportTracker;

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
        String memberId = jwt.getSubject();
        reviewCompletionService.complete(memberId, quizId, request.grade(),
                request.selectedChoice(), request.source());
        // 채점 트랜잭션이 커밋돼 커넥션을 반납한 뒤에 예약 갱신을 별도 짧은 트랜잭션으로 돌린다(DEV-609).
        // 채점 안에서 부르면 한 요청이 커넥션 2개를 겹쳐 쥐어 풀 크기만큼 채점이 겹치는 순간 교착했다.
        // reschedule 은 실패를 삼키므로(DEV-528) 예약 갱신이 채점 응답(204)을 바꾸지 않는다.
        pushRescheduler.reschedule(memberId);
        // 회독 완료 판정(DEV-631)도 같은 이유로 커밋 뒤에 돈다. 동시 채점 중 가장 늦게 커밋한
        // 요청의 판정이 모든 기록을 보므로 완료를 놓치지 않는다. track 도 실패를 삼킨다.
        folderReportTracker.track(quizId);
    }

    @Operation(summary = "회독 풀이 기록",
            description = "리포트의 \"같은 퀴즈로 한 번 더 풀기\" 등 회독 풀이를 기록한다(DEV-640). "
                    + "FSRS·복습 주기는 건드리지 않고 review_log만 남기므로 due가 미래인 카드도 허용한다. "
                    + "기록 후 회독 완료 판정이 이어서 돈다.")
    @ApiResponses({
            @ApiResponse(responseCode = "204", description = "기록 완료"),
            @ApiResponse(responseCode = "403", description = "해당 퀴즈 소유자가 아님"),
            @ApiResponse(responseCode = "404", description = "퀴즈를 찾을 수 없음"),
            @ApiResponse(responseCode = "409", description = "비활성·삭제된 카드")
    })
    @PostMapping("/{quizId}/attempt")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void attempt(@AuthenticationPrincipal Jwt jwt,
                        @Parameter(description = "퀴즈 ID", required = true) @PathVariable String quizId,
                        @RequestBody CompleteReviewRequest request) {
        reviewCompletionService.attempt(jwt.getSubject(), quizId, request.grade(),
                request.selectedChoice(), request.source());
        folderReportTracker.track(quizId);
    }
}
