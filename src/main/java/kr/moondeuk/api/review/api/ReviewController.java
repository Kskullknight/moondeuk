package kr.moondeuk.api.review.api;

import kr.moondeuk.api.review.api.dto.GenerateFromNotionRequest;
import kr.moondeuk.api.review.api.dto.JobResponse;
import kr.moondeuk.api.review.api.dto.StartedJobsResponse;
import kr.moondeuk.api.review.application.ReviewService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "복습 생성", description = "노션 페이지로부터 퀴즈(복습) 비동기 생성 및 작업 상태 조회")
@RestController
@RequestMapping("/api/reviews")
@RequiredArgsConstructor
public class ReviewController {

    private final ReviewService reviewService;

    @Operation(summary = "노션 기반 복습 생성 시작",
            description = "선택한 노션 페이지들에 대해 퀴즈 생성 작업을 비동기로 시작하고, 각 페이지의 작업 ID를 즉시 반환한다.")
    @ApiResponses({
            @ApiResponse(responseCode = "202", description = "작업 접수됨 — 각 페이지별 jobId 반환", useReturnTypeSchema = true),
            @ApiResponse(responseCode = "400", description = "잘못된 요청(연동 없음/다중 연동 시 connectionId 누락 등)"),
            @ApiResponse(responseCode = "404", description = "연동 또는 노션 페이지를 찾을 수 없음"),
            @ApiResponse(responseCode = "409", description = "연동이 폐기됨/필요함")
    })
    @PostMapping("/notion")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public StartedJobsResponse generateFromNotion(@AuthenticationPrincipal Jwt jwt,
                                                  @RequestBody GenerateFromNotionRequest request) {
        return StartedJobsResponse.from(reviewService.startNotionGeneration(
                jwt.getSubject(), request.connectionId(), request.notionPageIds()));
    }

    @Operation(summary = "복습 생성 작업 조회", description = "작업 ID로 퀴즈 생성 진행 상태·진척도·결과 폴더 ID를 조회한다.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "작업 상태 반환", useReturnTypeSchema = true),
            @ApiResponse(responseCode = "404", description = "해당 작업을 찾을 수 없음")
    })
    @GetMapping("/jobs/{jobId}")
    public JobResponse job(@AuthenticationPrincipal Jwt jwt,
                           @Parameter(description = "복습 생성 작업 ID", required = true) @PathVariable String jobId) {
        return JobResponse.from(reviewService.getJob(jwt.getSubject(), jobId));
    }
}
