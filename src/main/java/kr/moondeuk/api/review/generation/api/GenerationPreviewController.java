package kr.moondeuk.api.review.generation.api;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import kr.moondeuk.api.review.generation.api.dto.PdfSplitPreviewRequest;
import kr.moondeuk.api.review.generation.api.dto.PdfSplitPreviewResponse;
import kr.moondeuk.api.review.generation.api.dto.SplitPreviewRequest;
import kr.moondeuk.api.review.generation.api.dto.SplitPreviewResponse;
import kr.moondeuk.api.review.generation.api.dto.StackedGeneratePreviewRequest;
import kr.moondeuk.api.review.generation.api.dto.StackedGeneratePreviewResponse;
import kr.moondeuk.api.review.generation.api.dto.TokenCountPreviewRequest;
import kr.moondeuk.api.review.generation.api.dto.TokenCountPreviewResponse;
import kr.moondeuk.api.review.generation.application.PdfSplitPreviewService;
import kr.moondeuk.api.review.generation.application.SplitPreviewService;
import kr.moondeuk.api.review.generation.application.StackedQuizGenerationService;
import kr.moondeuk.api.review.generation.application.TokenCountPreviewService;
import kr.moondeuk.api.shared.config.DevApi;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

// 생성 미리보기(실험) 4종 — 개발자용 API(/api/dev/**) 표면.
// 앱 클라이언트 계약(QuizGenerationController, /api/reviews)과 섞이지 않도록 별도 컨트롤러로 분리했다.
// 서비스·DTO는 그대로 두고 매핑 경로만 /api/dev/previews/* 로 옮겼다.
@Tag(name = "개발자 API — 생성 미리보기(실험)",
        description = "개발자 전용 실험 엔드포인트. 청킹·토큰 계산·적층 생성 결과를 저장 없이 미리 본다. 앱 클라이언트 계약이 아니다.")
@RestController
@DevApi
@RequestMapping("/api/dev/previews")
@RequiredArgsConstructor
public class GenerationPreviewController {

    private final SplitPreviewService splitPreviewService;
    private final PdfSplitPreviewService pdfSplitPreviewService;
    private final StackedQuizGenerationService stackedQuizGenerationService;
    private final TokenCountPreviewService tokenCountPreviewService;

    @Operation(summary = "분할(청킹) 미리보기",
            description = "마크다운 파일을 헤더 기준으로 절단한 결과를 저장 없이 미리 보여준다.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "청크 목록 반환", useReturnTypeSchema = true),
            @ApiResponse(responseCode = "400", description = "fileId 누락·공백 또는 마크다운이 아닌 파일"),
            @ApiResponse(responseCode = "403", description = "콘텐츠 소유자가 아님"),
            @ApiResponse(responseCode = "404", description = "콘텐츠를 찾을 수 없음")
    })
    @PostMapping("/split")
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
    @PostMapping("/pdf-split")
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
    @PostMapping("/stacked-generate")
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
    @PostMapping("/token-count")
    public TokenCountPreviewResponse tokenCountPreview(@AuthenticationPrincipal Jwt jwt,
                                                       @RequestBody TokenCountPreviewRequest request) {
        return TokenCountPreviewResponse.from(tokenCountPreviewService.preview(
                jwt.getSubject(), request.fileId(), request.modelId(), request.userPrompt()));
    }

}
