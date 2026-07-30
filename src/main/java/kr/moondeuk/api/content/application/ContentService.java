package kr.moondeuk.api.content.application;

import kr.moondeuk.api.connection.application.NotionPageReader;
import kr.moondeuk.api.connection.exception.ConnectionAccessDeniedException;
import kr.moondeuk.api.connection.exception.ConnectionNotFoundException;
import kr.moondeuk.api.connection.exception.ConnectionRevokedException;
import kr.moondeuk.api.connection.exception.NotionApiException;
import kr.moondeuk.api.connection.exception.NotionPageIncompleteException;
import kr.moondeuk.api.connection.exception.NotionPageNotFoundException;
import kr.moondeuk.api.connection.exception.NotionUnauthorizedException;
import kr.moondeuk.api.content.application.dto.PresignedUpload;
import kr.moondeuk.api.content.domain.Content;
import kr.moondeuk.api.content.domain.FileSource;
import kr.moondeuk.api.content.domain.FileType;
import kr.moondeuk.api.content.domain.UploadLimitPolicy;
import kr.moondeuk.api.content.exception.EmptyNotionPageException;
import kr.moondeuk.api.content.exception.EmptyUploadedFileException;
import kr.moondeuk.api.content.exception.FileSizeLimitExceededException;
import kr.moondeuk.api.content.exception.NotionPageSizeLimitExceededException;
import kr.moondeuk.api.content.infrastructure.S3.S3ContentWriter;
import kr.moondeuk.api.content.infrastructure.S3.S3UploadUrlIssuer;
import kr.moondeuk.api.content.repository.ContentRepository;
import kr.moondeuk.api.shared.analytics.PostHogAnalytics;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.UUID;

// 콘텐츠(노션 페이지 마크다운·업로드 파일)를 S3에 저장하고 file 레코드로 추적한다.
// review는 여기서 만든 fileId를 소비해 문제를 생성한다(업로드 책임은 content 소유).
@Slf4j
@Service
@RequiredArgsConstructor
public class ContentService {

    private static final String MARKDOWN_CONTENT_TYPE = "text/markdown";
    private static final Duration UPLOAD_URL_EXPIRY = Duration.ofMinutes(5);

    private final ContentRepository contentRepository;
    private final S3ContentWriter s3ContentWriter;
    private final S3UploadUrlIssuer uploadUrlIssuer;
    private final NotionPageReader notionPageReader;
    private final PostHogAnalytics analytics;
    private final UploadLimitPolicy uploadLimitPolicy;

    // 노션 페이지를 서버가 직접 fetch해 마크다운으로 S3에 저장한다.
    // 이미 올린 페이지면 같은 키에 덮어쓰고 기존 file 레코드를 갱신한다(페이지당 객체·레코드 1개 유지).
    public Content uploadNotionPage(String memberId, String connectionId, String notionPageId) {
        // TODO: 노션 페이지가 서버의 힙에 저장됨
        try {
            NotionPageReader.NotionPageContent page = notionPageReader.fetchPageMarkdown(memberId, connectionId, notionPageId);

            if (page.hasNoContent()) {
                log.warn("노션 페이지 콘텐츠 없음: memberId={}, pageId={}", memberId, notionPageId);
                throw new EmptyNotionPageException(notionPageId);
            }

            long size = page.markdown().getBytes(StandardCharsets.UTF_8).length;

            if (uploadLimitPolicy.exceedsSourceSize(size)) {
                log.warn("노션 페이지 크기 한도 초과: memberId={}, pageId={}, size={}, limit={}",
                        memberId, notionPageId, size, uploadLimitPolicy.getMaxSourceSizeBytes());
                throw new NotionPageSizeLimitExceededException(size, uploadLimitPolicy.getMaxSourceSizeBytes());
            }

            Content result = contentRepository.findByMemberIdAndNotionPageId(memberId, notionPageId)
                    .map(existing -> {
                        // 키는 페이지 ID 기반이라 항상 동일 — 같은 키에 putObject하면 S3가 덮어쓴다
                        String key = Content.generateKey(memberId, FileSource.NOTION, existing.getNotionPageId(), FileType.MD);
                        String url = s3ContentWriter.upload(key, page.markdown(), MARKDOWN_CONTENT_TYPE);
                        existing.refreshContent(size, url);
                        return contentRepository.save(existing);
                    })
                    .orElseGet(() -> {
                        String contentId = UUID.randomUUID().toString();
                        String key = Content.generateKey(memberId, FileSource.NOTION, notionPageId, FileType.MD);
                        String url = s3ContentWriter.upload(key, page.markdown(), MARKDOWN_CONTENT_TYPE);
                        Content content = Content.createFromNotion(contentId, memberId, page.title(),
                                FileType.MD, size, url, notionPageId);
                        try {
                            return contentRepository.save(content);
                        } catch (DataIntegrityViolationException e) {
                            // 동시 중복 요청의 승자가 먼저 저장함 — 그 레코드를 반환해 멱등하게 응답한다
                            return contentRepository.findByMemberIdAndNotionPageId(memberId, notionPageId)
                                    .orElseThrow(() -> e);
                        }
                    });
            analytics.notionImportCompleted(memberId);
            return result;
        } catch (RuntimeException e) {
            analytics.notionImportFailed(memberId, notionImportFailureReason(e));
            throw e;
        }
    }

    private static String notionImportFailureReason(RuntimeException e) {
        if (e instanceof ConnectionRevokedException) return "connection_revoked";
        if (e instanceof NotionUnauthorizedException) return "unauthorized";
        if (e instanceof NotionPageIncompleteException) return "notion_page_incomplete";
        if (e instanceof NotionApiException) return "notion_api_error";
        if (e instanceof ConnectionNotFoundException) return "connection_not_found";
        if (e instanceof NotionPageNotFoundException) return "page_not_found";
        if (e instanceof ConnectionAccessDeniedException) return "access_denied";
        if (e instanceof NotionPageSizeLimitExceededException) return "notion_page_size_exceeded";
        return "unknown";
    }

    // 클라이언트 직접 업로드용 프리사인드 PUT URL을 발급한다. 이 시점엔 DB에 저장하지 않는다.
    // fileSize는 필수 — 한도 초과 파일은 업로드 전에 거부한다.
    public PresignedUpload presignUpload(String memberId, String fileName, String contentType, Long fileSize) {
        FileType fileType = FileType.from(fileName);

        // 도메인 영역으로 넘기기
        if (fileSize == null || fileSize <= 0) {
            throw new IllegalArgumentException("fileSize는 1 이상의 필수 값입니다.");
        }

        if (uploadLimitPolicy.exceedsSourceSize(fileSize)) {
            log.warn("업로드 한도 초과 presign 거부: memberId={}, fileSize={}, limit={}",
                    memberId, fileSize, uploadLimitPolicy.getMaxSourceSizeBytes());
            throw new FileSizeLimitExceededException(fileSize, uploadLimitPolicy.getMaxSourceSizeBytes());
        }

        String baseName = fileName.substring(0, fileName.lastIndexOf('.'));

        String contentId = UUID.randomUUID().toString();
        String key = Content.generateKey(memberId, FileSource.FILE, contentId + "-" + baseName, fileType);

        String uploadUrl = uploadUrlIssuer.presignPut(key, contentType, fileSize, UPLOAD_URL_EXPIRY);

        return new PresignedUpload(contentId, uploadUrl, UPLOAD_URL_EXPIRY.toSeconds());
    }

    // 클라이언트가 S3에 올린 뒤 호출. S3에 실제로 있는지 확인하고 있으면 file 레코드를 생성한다.
    public Content completeUpload(String memberId, String contentId, String fileName) {
        FileType fileType = FileType.from(fileName);
        String baseName = fileName.substring(0, fileName.lastIndexOf('.'));

        String key = Content.generateKey(memberId, FileSource.FILE, contentId + "-" + baseName, fileType);
        S3UploadUrlIssuer.UploadedObject uploaded = uploadUrlIssuer.verifyUploaded(key);

        if (uploaded.size() == 0) {
            log.warn("빈 파일 업로드 완료 요청 거부: memberId={}, contentId={}", memberId, contentId);
            deleteRejectedUpload(key);
            throw new EmptyUploadedFileException(fileName);
        }

        if (uploadLimitPolicy.exceedsSourceSize(uploaded.size())) {
            log.warn("업로드 한도 초과 complete 거부: memberId={}, contentId={}, size={}, limit={}",
                    memberId, contentId, uploaded.size(), uploadLimitPolicy.getMaxSourceSizeBytes());
            deleteRejectedUpload(key);
            throw new FileSizeLimitExceededException(uploaded.size(), uploadLimitPolicy.getMaxSourceSizeBytes());
        }

        Content content = Content.create(contentId, memberId, fileName, fileType,
                uploaded.size(), uploaded.url());

        return contentRepository.save(content);
    }

    // 거부된 객체 정리는 부수 작업 — 실패해도 검증 결과(400)를 가리지 않는다.
    private void deleteRejectedUpload(String key) {
        try {
            uploadUrlIssuer.deleteUploaded(key);
        } catch (RuntimeException e) {
            log.warn("거부된 업로드 객체 삭제 실패: key={}", key, e);
        }
    }
}
