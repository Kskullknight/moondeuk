package kr.moondeuk.api.content.api;

import kr.moondeuk.api.content.api.dto.CompleteUploadRequest;
import kr.moondeuk.api.content.api.dto.ContentResponse;
import kr.moondeuk.api.content.api.dto.PresignUploadRequest;
import kr.moondeuk.api.content.api.dto.PresignUploadResponse;
import kr.moondeuk.api.content.api.dto.UploadNotionRequest;
import kr.moondeuk.api.content.application.FileUploadService;
import kr.moondeuk.api.content.application.NotionUploadService;
import kr.moondeuk.api.content.application.dto.PresignedUpload;
import kr.moondeuk.api.shared.auth.LoginMemberId;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/content")
@RequiredArgsConstructor
public class ContentController implements ContentApi {

    private final NotionUploadService notionUploadService;
    private final FileUploadService fileUploadService;

    @PostMapping("/notion")
    @ResponseStatus(HttpStatus.CREATED)
    public ContentResponse uploadNotion(@LoginMemberId String memberId,
                                        @RequestBody UploadNotionRequest request) {
        return ContentResponse.from(notionUploadService.uploadNotionPage(
                memberId, request.connectionId(), request.notionPageId()));
    }

    @PostMapping("/files/presign")
    @ResponseStatus(HttpStatus.CREATED)
    public PresignUploadResponse presignFile(@LoginMemberId String memberId,
                                             @RequestBody PresignUploadRequest request) {
        PresignedUpload issued = fileUploadService.presignUpload(
                memberId, request.fileName(), request.contentType(), request.fileSize());
        return new PresignUploadResponse(issued.contentId(), issued.uploadUrl(), issued.expiresInSeconds());
    }

    @PostMapping("/files/{contentId}/complete")
    @ResponseStatus(HttpStatus.CREATED)
    public ContentResponse completeFile(@LoginMemberId String memberId,
                                        @PathVariable String contentId,
                                        @RequestBody CompleteUploadRequest request) {
        return ContentResponse.from(
                fileUploadService.completeUpload(memberId, contentId, request.fileName()));
    }
}
