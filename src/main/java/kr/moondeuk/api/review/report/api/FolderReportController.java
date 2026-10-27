package kr.moondeuk.api.review.report.api;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import kr.moondeuk.api.review.generation.api.dto.RegenerationStartedResponse;
import kr.moondeuk.api.review.generation.application.regenerate.QuizRegenerationService;
import kr.moondeuk.api.review.report.api.dto.FolderReportDetailResponse;
import kr.moondeuk.api.review.report.api.dto.FolderReportListResponse;
import kr.moondeuk.api.review.report.application.FolderReportQueryService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "폴더 리포트", description = "회독 완료 리포트 목록·상세 조회(DEV-631)")
@RestController
@RequestMapping("/api/reviews/reports")
@RequiredArgsConstructor
public class FolderReportController {

    private final FolderReportQueryService folderReportQueryService;
    private final QuizRegenerationService quizRegenerationService;

    @Operation(summary = "리포트 목록",
            description = "완료된 회독 리포트를 최근 완료 순으로 반환한다. folderId를 주면 그 폴더만, "
                    + "없으면 회원 전체 폴더. 남의 폴더·없는 폴더는 조용히 걸러져 빈 목록이 된다.")
    @ApiResponses(@ApiResponse(responseCode = "200", description = "리포트 목록", useReturnTypeSchema = true))
    @GetMapping
    public FolderReportListResponse list(@AuthenticationPrincipal Jwt jwt,
            @Parameter(description = "폴더 ID(선택)") @RequestParam(required = false) String folderId) {
        return folderReportQueryService.list(jwt.getSubject(), folderId);
    }

    @Operation(summary = "리포트 상세",
            description = "기간 내 풀이 기록을 집계해 주제별 정답률(낮은 순)·약점 개념·습관 지표·직전 회독 수치를 "
                    + "반환한다. 처음 열람하면 read_at이 기록된다. 무료 회원은 무료 체험한 리포트만 access=FULL, "
                    + "그 밖은 TEASER 로 정답률·직전 회독 대비·기간만 보내고 습관·주제·문항은 뺀다(DEV-671).")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "리포트 상세", useReturnTypeSchema = true),
            @ApiResponse(responseCode = "403", description = "해당 리포트 소유자가 아님"),
            @ApiResponse(responseCode = "404", description = "리포트가 없거나 아직 완료되지 않은 회독")
    })
    @GetMapping("/{reportId}")
    public FolderReportDetailResponse detail(@AuthenticationPrincipal Jwt jwt,
            @Parameter(description = "리포트 ID", required = true) @PathVariable String reportId) {
        return folderReportQueryService.detail(jwt.getSubject(), reportId);
    }

    @Operation(summary = "리포트 무료 1회 체험",
            description = "무료 회원이 이 리포트를 체험으로 열어 전체(FULL) 상세를 받는다. 회원당 한 번 — 같은 리포트로 다시 "
                    + "부르면 그대로 상세, 다른 리포트에 이미 썼으면 409. 프리미엄은 기록 없이 상세만 돌려준다.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "체험 기록 후 전체 상세", useReturnTypeSchema = true),
            @ApiResponse(responseCode = "403", description = "해당 리포트 소유자가 아님"),
            @ApiResponse(responseCode = "404", description = "리포트가 없거나 아직 완료되지 않은 회독"),
            @ApiResponse(responseCode = "409", description = "무료 체험을 이미 다른 리포트에 사용함(code REPORT_FREE_TRIAL_USED)")
    })
    @PostMapping("/{reportId}/free-trial")
    public FolderReportDetailResponse startFreeTrial(@AuthenticationPrincipal Jwt jwt,
            @Parameter(description = "리포트 ID", required = true) @PathVariable String reportId) {
        return folderReportQueryService.startFreeTrial(jwt.getSubject(), reportId);
    }

    @Operation(summary = "약점 기반 후속 퀴즈 재생성 시작",
            description = "최신 완료 리포트의 약점 개념으로 폴더의 퀴즈를 다시 만든다(DEV-634). 폴더를 선점하고 비동기 잡을 "
                    + "시작해 202 와 jobId 를 돌려주며, 진행은 GET /api/reviews/jobs/{jobId} 로 폴링한다. "
                    + "프리미엄이거나 이 리포트로 무료 체험 중이면서 재생성 체험을 쓰지 않은 회원만 가능하다.")
    @ApiResponses({
            @ApiResponse(responseCode = "202", description = "재생성 잡 시작", useReturnTypeSchema = true),
            @ApiResponse(responseCode = "403", description = "해당 리포트 소유자가 아니거나 프리미엄·체험 자격 없음(code PREMIUM_REQUIRED)"),
            @ApiResponse(responseCode = "404", description = "리포트가 없거나 아직 완료되지 않은 회독"),
            @ApiResponse(responseCode = "409", description = "최신 리포트 아님(REPORT_NOT_LATEST)·이미 재생성함(REPORT_ALREADY_REGENERATED)"
                    + "·약점 개념 없음(NO_WEAK_CONCEPTS)·재생성 진행 중(REGENERATION_IN_PROGRESS)")
    })
    @PostMapping("/{reportId}/regenerate")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public RegenerationStartedResponse regenerate(@AuthenticationPrincipal Jwt jwt,
            @Parameter(description = "리포트 ID", required = true) @PathVariable String reportId) {
        return quizRegenerationService.start(jwt.getSubject(), reportId);
    }
}
