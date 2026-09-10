package kr.moondeuk.api.review.generation.api;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import kr.moondeuk.api.review.generation.api.dto.GenerateReviewRequest;
import kr.moondeuk.api.review.generation.api.dto.JobResponse;
import kr.moondeuk.api.review.generation.api.dto.PdfSplitPreviewRequest;
import kr.moondeuk.api.review.generation.api.dto.PdfSplitPreviewResponse;
import kr.moondeuk.api.review.generation.api.dto.SplitPreviewRequest;
import kr.moondeuk.api.review.generation.api.dto.SplitPreviewResponse;
import kr.moondeuk.api.review.generation.api.dto.StackedGeneratePreviewRequest;
import kr.moondeuk.api.review.generation.api.dto.StackedGeneratePreviewResponse;
import kr.moondeuk.api.review.generation.api.dto.StartedJobsResponse;
import kr.moondeuk.api.review.generation.api.dto.TokenCountPreviewRequest;
import kr.moondeuk.api.review.generation.api.dto.TokenCountPreviewResponse;
import kr.moondeuk.api.review.generation.application.PdfSplitPreviewService;
import kr.moondeuk.api.review.generation.application.ReviewService;
import kr.moondeuk.api.review.generation.application.SplitPreviewService;
import kr.moondeuk.api.review.generation.application.StackedQuizGenerationService;
import kr.moondeuk.api.review.generation.application.TokenCountPreviewService;
import kr.moondeuk.api.review.generation.application.dto.FolderPlan;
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

import java.util.List;

@Tag(name = "복습 생성", description = "업로드된 콘텐츠(파일)로부터 폴더 단위 퀴즈 비동기 생성 및 작업 상태 조회")
@RestController
@RequestMapping("/api/reviews")
@RequiredArgsConstructor
public class QuizGenerationController {

    private final ReviewService reviewService;
    private final SplitPreviewService splitPreviewService;
    private final PdfSplitPreviewService pdfSplitPreviewService;
    private final StackedQuizGenerationService stackedQuizGenerationService;
    private final TokenCountPreviewService tokenCountPreviewService;

    @Operation(summary = "복습 생성 시작",
            description = "폴더 단위로 퀴즈 생성 작업을 비동기로 시작하고, 폴더당 작업 ID를 즉시 반환한다.")
    @ApiResponses({
            @ApiResponse(responseCode = "202", description = "작업 접수됨 — 폴더별 jobId 반환", useReturnTypeSchema = true),
            @ApiResponse(responseCode = "400", description = "잘못된 요청(folders 누락·fileIds 비어 있음 등) / LLM 입력 토큰 상한 초과(code=LLM_INPUT_TOKEN_EXCEEDED, fileId·limit·actual 포함) / 콘텐츠 파일을 읽을 수 없음(code=SOURCE_PARSE_FAILED, fileId·fileName 포함)"),
            @ApiResponse(responseCode = "403", description = "콘텐츠 소유자가 아님"),
            @ApiResponse(responseCode = "404", description = "콘텐츠를 찾을 수 없음"),
            @ApiResponse(responseCode = "502", description = "토큰 계산 provider 호출 실패(code=TOKEN_COUNT_FAILED)")
    })
    @PostMapping
    @ResponseStatus(HttpStatus.ACCEPTED)
    public StartedJobsResponse generate(@AuthenticationPrincipal Jwt jwt,
                                        @RequestBody GenerateReviewRequest request) {
        List<FolderPlan> folders = request.folders().stream()
                .map(f -> new FolderPlan(f.name(), f.fileIds()))
                .toList();
        return StartedJobsResponse.from(reviewService.startGeneration(jwt.getSubject(), folders));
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

    @Operation(summary = "분할(청킹) 미리보기",
            description = "마크다운 파일을 헤더 기준으로 절단한 결과를 저장 없이 미리 보여준다.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "청크 목록 반환", useReturnTypeSchema = true),
            @ApiResponse(responseCode = "400", description = "fileId 누락·공백 또는 마크다운이 아닌 파일"),
            @ApiResponse(responseCode = "403", description = "콘텐츠 소유자가 아님"),
            @ApiResponse(responseCode = "404", description = "콘텐츠를 찾을 수 없음")
    })
    @PostMapping("/split-preview")
    public SplitPreviewResponse splitPreview(@AuthenticationPrincipal Jwt jwt,
                                             @RequestBody SplitPreviewRequest request) {
        return SplitPreviewResponse.from(splitPreviewService.preview(
                jwt.getSubject(), request.fileId(),
                request.minChars(), request.maxChars(), request.forceMergeChars()));
    }

    @Operation(summary = "PDF 분할(청킹) 미리보기 — 실험(DEV-423)",
            description = "PDF 페이지를 바이트 예산(또는 고정 페이지 수)으로 묶은 부분 PDF 슬라이스를 만들고, "
                    + "파생 PDF + manifest를 S3(chunkingfile 프리픽스, TTL 태그)에 남긴다.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "previewId + 슬라이스 목록 반환", useReturnTypeSchema = true),
            @ApiResponse(responseCode = "400", description = "필수 누락·모드 동시 지정·PDF 아닌 파일·손상/비밀번호 보호 PDF(소유자 비밀번호만 걸린 파일은 허용)"),
            @ApiResponse(responseCode = "403", description = "콘텐츠 소유자가 아님"),
            @ApiResponse(responseCode = "404", description = "콘텐츠를 찾을 수 없음")
    })
    @PostMapping("/pdf-split-preview")
    public PdfSplitPreviewResponse pdfSplitPreview(@AuthenticationPrincipal Jwt jwt,
                                                   @RequestBody PdfSplitPreviewRequest request) {
        return PdfSplitPreviewResponse.from(pdfSplitPreviewService.preview(
                jwt.getSubject(), request.fileId(), request.maxSliceBytes(), request.pagesPerSlice()));
    }

    @Operation(summary = "적층(롤링 요약) 생성 미리보기 — 실험(DEV-415)",
            description = "마크다운을 헤더 기준으로 청킹해 지정 모델로 롤링 요약을 적층한 뒤 최종 요약에서 퀴즈를 "
                    + "생성한다. 결과를 저장하지 않는 실험 전용 엔드포인트.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "생성 문항 + 단계별 요약 메타 반환", useReturnTypeSchema = true),
            @ApiResponse(responseCode = "400", description = "fileId·summaryModelId 누락 또는 마크다운이 아닌 파일"),
            @ApiResponse(responseCode = "403", description = "콘텐츠 소유자가 아님"),
            @ApiResponse(responseCode = "404", description = "콘텐츠를 찾을 수 없음")
    })
    @PostMapping("/stacked-generate-preview")
    public StackedGeneratePreviewResponse stackedGeneratePreview(@AuthenticationPrincipal Jwt jwt,
                                                                 @RequestBody StackedGeneratePreviewRequest request) {
        if (request.summaryModelId() == null || request.summaryModelId().isBlank()) {
            throw new IllegalArgumentException("summaryModelId는 필수입니다");
        }
        return StackedGeneratePreviewResponse.from(stackedQuizGenerationService.generate(
                jwt.getSubject(), request.fileId(), request.summaryModelId(),
                request.minChars(), request.maxChars(), request.forceMergeChars()));
    }

    @Operation(summary = "입력 토큰 계산 미리보기 — 실험(DEV-438)",
            description = "업로드 파일(MD·PDF·TXT·DOC·DOCX)을 퀴즈 생성과 같은 document 블록으로 조립해 LLM 입력 토큰 수를 "
                    + "미리 계산한다. 저장 없음. 텍스트는 provider 설정(bedrock=CountTokens / local=JTokkit 근사)을 따르고, "
                    + "이미지·PDF 페이지는 로컬 추정(28px 패치식, PDF는 페이지당 모델 티어 상한)으로 합산한다. "
                    + "DOC·DOCX는 서버가 추출한 본문 텍스트로 근사한다.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "modelId + inputTokens 반환", useReturnTypeSchema = true),
            @ApiResponse(responseCode = "400", description = "fileId 누락·미지원 입력·손상 미디어"),
            @ApiResponse(responseCode = "403", description = "콘텐츠 소유자가 아님"),
            @ApiResponse(responseCode = "404", description = "콘텐츠를 찾을 수 없음"),
            @ApiResponse(responseCode = "502", description = "토큰 계산 provider 호출 실패")
    })
    @PostMapping("/token-count-preview")
    public TokenCountPreviewResponse tokenCountPreview(@AuthenticationPrincipal Jwt jwt,
                                                       @RequestBody TokenCountPreviewRequest request) {
        return TokenCountPreviewResponse.from(tokenCountPreviewService.preview(
                jwt.getSubject(), request.fileId(), request.modelId(), request.userPrompt()));
    }

}
