package kr.moondeuk.api.review.report.api;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import kr.moondeuk.api.review.report.api.dto.FolderReportDetailResponse;
import kr.moondeuk.api.review.report.api.dto.FolderReportListResponse;
import kr.moondeuk.api.review.report.application.FolderReportQueryService;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "폴더 리포트", description = "회독 완료 리포트 목록·상세 조회(DEV-631)")
@RestController
@RequestMapping("/api/reviews/reports")
@RequiredArgsConstructor
public class FolderReportController {

    private final FolderReportQueryService folderReportQueryService;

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
}
