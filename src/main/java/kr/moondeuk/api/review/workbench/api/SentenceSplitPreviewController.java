package kr.moondeuk.api.review.workbench.api;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import kr.moondeuk.api.review.workbench.api.dto.SentenceSplitPreviewRequest;
import kr.moondeuk.api.review.workbench.api.dto.SentenceSplitPreviewResponse;
import kr.moondeuk.api.review.generation.application.sentence.SentenceChunkOptions;
import kr.moondeuk.api.review.workbench.application.sentence.SentenceSplitPreviewService;
import kr.moondeuk.api.shared.config.DevApi;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

// 문장 청킹 미리보기(추적 탭) — 개발자용 API(/api/dev/previews/*). 생성 없이 청킹만 돌려 문장·거리·컷·청크를 그대로 돌려준다.
// 워크벤치 sentence 파이프라인과 같은 SentenceChunker 를 쓰므로 여기서 본 청크가 생성에 들어가는 청크다.
@Tag(name = "개발자 API — 생성 미리보기(실험)")
@RestController
@DevApi
@RequestMapping("/api/dev/previews")
public class SentenceSplitPreviewController {

    private final SentenceSplitPreviewService service;

    public SentenceSplitPreviewController(SentenceSplitPreviewService service) {
        this.service = service;
    }

    @Operation(summary = "문장 청킹 미리보기(추적)",
            description = "md·txt 는 운영 분할기, pdf·ppt·pptx 는 운영 텍스트 변환으로 원본 청크를 만든 뒤 문장 단위 임베딩 거리의 "
                    + "백분위 임계로 청크를 나눈 결과를 문장·거리·컷·청크 순으로 돌려준다. 저장·생성 없음.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "문장·거리·컷·청크", useReturnTypeSchema = true),
            @ApiResponse(responseCode = "400", description = "fileId 누락·옵션 범위 오류·doc/docx"),
            @ApiResponse(responseCode = "403", description = "콘텐츠 소유자가 아님"),
            @ApiResponse(responseCode = "404", description = "콘텐츠를 찾을 수 없음")
    })
    @PostMapping("/sentence-split")
    public SentenceSplitPreviewResponse sentenceSplit(@AuthenticationPrincipal Jwt jwt,
                                                      @RequestBody SentenceSplitPreviewRequest request) {
        SentenceChunkOptions options = SentenceChunkOptions.of(request.percentile(), request.maxChars(),
                request.minChars(), request.minFragmentChars(), request.window());
        return SentenceSplitPreviewResponse.from(service.preview(jwt.getSubject(), request.fileId(), options,
                request.transcribeModelId()));
    }
}
