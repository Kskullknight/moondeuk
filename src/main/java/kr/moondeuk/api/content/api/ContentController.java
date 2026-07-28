package kr.moondeuk.api.content.api;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import kr.moondeuk.api.content.api.dto.CompleteUploadRequest;
import kr.moondeuk.api.content.api.dto.ContentResponse;
import kr.moondeuk.api.content.api.dto.PresignUploadRequest;
import kr.moondeuk.api.content.api.dto.PresignUploadResponse;
import kr.moondeuk.api.content.api.dto.UploadNotionRequest;
import kr.moondeuk.api.content.application.ContentService;
import kr.moondeuk.api.content.application.dto.PresignedUpload;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "콘텐츠 업로드", description = "노션 페이지·파일을 S3에 저장하고 복습 생성에 쓸 콘텐츠(파일)를 만든다")
@RestController
@RequestMapping("/api/content")
@RequiredArgsConstructor
public class ContentController {

    private final ContentService contentService;

    @Operation(summary = "노션 페이지 업로드",
            description = "선택한 노션 페이지의 마크다운을 서버가 가져와 S3에 저장하고 콘텐츠를 생성한다. "
                    + "같은 페이지를 다시 업로드하면 기존 콘텐츠를 최신 내용으로 덮어쓰고 같은 fileId를 반환한다.")
    @ApiResponses({
            @ApiResponse(responseCode = "201", description = "콘텐츠 생성됨", useReturnTypeSchema = true),
            @ApiResponse(responseCode = "400", description = "노션 페이지에 학습할 콘텐츠가 없음 / 크기 한도 초과(code=SOURCE_SIZE_EXCEEDED, limit·actual 포함)"),
            @ApiResponse(responseCode = "403", description = "연동 소유자가 아님"),
            @ApiResponse(responseCode = "404", description = "연동 또는 노션 페이지를 찾을 수 없음"),
            @ApiResponse(responseCode = "409", description = "연동이 폐기됨")
    })
    @PostMapping("/notion")
    @ResponseStatus(HttpStatus.CREATED)
    public ContentResponse uploadNotion(@AuthenticationPrincipal Jwt jwt,
                                        @RequestBody UploadNotionRequest request) {
        return ContentResponse.from(contentService.uploadNotionPage(
                jwt.getSubject(), request.connectionId(), request.notionPageId()));
    }

    @Operation(summary = "파일 업로드 URL 발급",
            description = "MD/PDF 파일을 S3에 직접 PUT할 수 있는 프리사인드 URL(5분 만료)을 발급한다. DB 저장은 complete 시점. "
                    + "fileSize는 필수이며 크기 한도 검증 후 서명(Content-Length)에 바인딩된다 — 신고한 크기와 다른 바디는 S3가 거부한다.")
    @ApiResponses({
            @ApiResponse(responseCode = "201", description = "발급됨", useReturnTypeSchema = true),
            @ApiResponse(responseCode = "400", description = "지원하지 않는 파일 형식(code=UNSUPPORTED_FILE_TYPE, fileName·allowedExtensions 포함) "
                    + "/ fileSize 누락·0 이하 / 크기 한도 초과(code=SOURCE_SIZE_EXCEEDED, limit·actual 포함)")
    })
    @PostMapping("/files/presign")
    @ResponseStatus(HttpStatus.CREATED)
    public PresignUploadResponse presignFile(@AuthenticationPrincipal Jwt jwt,
                                             @RequestBody PresignUploadRequest request) {
        PresignedUpload issued = contentService.presignUpload(
                jwt.getSubject(), request.fileName(), request.contentType(), request.fileSize());
        return new PresignUploadResponse(issued.contentId(), issued.uploadUrl(), issued.expiresInSeconds());
    }

    @Operation(summary = "파일 업로드 완료 확정",
            description = "S3에 올린 파일의 존재를 검증하고 콘텐츠를 생성한다. 업로드가 확인되지 않거나 파일이 비어 있으면 400. "
                    + "실제 크기가 한도를 넘으면 400을 반환하고 올라간 객체는 즉시 삭제한다.")
    @ApiResponses({
            @ApiResponse(responseCode = "201", description = "콘텐츠 생성됨", useReturnTypeSchema = true),
            @ApiResponse(responseCode = "400", description = "업로드된 파일을 찾을 수 없거나 파일이 비어 있음 "
                    + "/ 실제 크기가 한도 초과(code=SOURCE_SIZE_EXCEEDED, limit·actual 포함, 객체 즉시 삭제)")
    })
    @PostMapping("/files/{contentId}/complete")
    @ResponseStatus(HttpStatus.CREATED)
    public ContentResponse completeFile(@AuthenticationPrincipal Jwt jwt,
                                        @PathVariable String contentId,
                                        @RequestBody CompleteUploadRequest request) {
        return ContentResponse.from(
                contentService.completeUpload(jwt.getSubject(), contentId, request.fileName()));
    }
}
