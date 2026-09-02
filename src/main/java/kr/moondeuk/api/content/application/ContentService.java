package kr.moondeuk.api.content.application;

import kr.moondeuk.api.connection.application.NotionPageContentReader;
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
import kr.moondeuk.api.content.exception.NotionImageRelocationException;
import kr.moondeuk.api.content.exception.NotionPageSizeLimitExceededException;
import kr.moondeuk.api.content.exception.S3UploadException;
import kr.moondeuk.api.content.infrastructure.S3.S3ContentWriter;
import kr.moondeuk.api.content.infrastructure.S3.S3UploadUrlIssuer;
import kr.moondeuk.api.content.infrastructure.notion.NotionImageRelocator;
import kr.moondeuk.api.content.repository.ContentRepository;
import kr.moondeuk.api.shared.analytics.PostHogAnalytics;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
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
    private final NotionPageContentReader notionPageContentReader;
    private final PostHogAnalytics analytics;
    private final UploadLimitPolicy uploadLimitPolicy;
    private final NotionImageRelocator notionImageRelocator;
    private final NotionUploadRecorder notionUploadRecorder;

    // 노션 페이지를 서버가 직접 fetch해 마크다운으로 S3에 저장한다.
    // 이미 올린 페이지면 같은 키에 덮어쓰고 기존 file 레코드를 갱신한다(페이지당 객체·레코드 1개 유지).
    public Content uploadNotionPage(String memberId, String connectionId, String notionPageId) {
        // TODO: 노션 페이지가 서버의 힙에 저장됨
        try {
            NotionPageContentReader.NotionPageContent page = notionPageContentReader.fetchPageMarkdown(memberId, connectionId, notionPageId);

            // 이미지 이관을 빈 문서·크기 검증보다 먼저 — 치환된 본문 기준으로 판정해야 한다.
            // 노션 이미지 URL은 1시간 만료라, 옮기지 못하면 업로드 전체가 실패한다(부분 성공 없음).
            NotionImageRelocator.RelocatedMarkdown relocated =
                    notionImageRelocator.relocate(memberId, notionPageId, page.markdown());

            if (new NotionPageContentReader.NotionPageContent(page.title(), relocated.markdown()).hasNoContent()) {
                log.warn("노션 페이지 콘텐츠 없음: memberId={}, pageId={}", memberId, notionPageId);
                throw new EmptyNotionPageException(notionPageId);
            }

            long size = relocated.markdown().getBytes(StandardCharsets.UTF_8).length;

            if (uploadLimitPolicy.exceedsSourceSize(size)) {
                log.warn("노션 페이지 크기 한도 초과: memberId={}, pageId={}, size={}, limit={}",
                        memberId, notionPageId, size, uploadLimitPolicy.getMaxSourceSizeBytes());
                throw new NotionPageSizeLimitExceededException(size, uploadLimitPolicy.getMaxSourceSizeBytes());
            }

            // 키는 페이지 ID 기반이라 항상 동일 — 같은 키에 putObject하면 S3가 덮어쓴다.
            // S3 IO는 트랜잭션(recorder) 밖 — 여기서 죽으면 객체만 남지만 키가 결정적이라 재시도가 덮어쓴다.
            String key = Content.generateKey(memberId, FileSource.NOTION, notionPageId, FileType.MD);
            String url = s3ContentWriter.upload(key, relocated.markdown(), MARKDOWN_CONTENT_TYPE);

            NotionUploadRecorder.NotionUploadRecord recorded;
            try {
                recorded = notionUploadRecorder.record(memberId, notionPageId, page.title(), size, url,
                        relocated.images());
            } catch (DataIntegrityViolationException e) {
                // 동시 중복 요청의 승자가 먼저 저장함 — 그 레코드를 반환해 멱등하게 응답한다.
                // 승자의 이미지 행·객체는 건드리지 않는다(고아는 다음 업로드에서 다시 정리된다).
                Content existing = contentRepository.findByMemberIdAndNotionPageId(memberId, notionPageId)
                        .orElseThrow(() -> e);
                analytics.notionImportCompleted(memberId);
                return existing;
            }

            deleteStaleImages(recorded.staleKeys());
            analytics.notionImportCompleted(memberId);
            return recorded.content();
        } catch (RuntimeException e) {
            analytics.notionImportFailed(memberId, notionImportFailureReason(e));
            throw e;
        }
    }

    // 커밋 후 best-effort 정리 — 실패는 warn만 남긴다. 고아는 다음 업로드에서 차집합으로 다시 잡힌다.
    private void deleteStaleImages(List<String> staleKeys) {
        for (String staleKey : staleKeys) {
            try {
                s3ContentWriter.delete(staleKey);
            } catch (RuntimeException e) {
                log.warn("고아 이미지 객체 삭제 실패(다음 업로드에서 재정리): key={}", staleKey, e);
            }
        }
    }

    private static String notionImportFailureReason(RuntimeException e) {
        if (e instanceof ConnectionRevokedException) return "connection_revoked";
        if (e instanceof NotionUnauthorizedException) return "unauthorized";
        if (e instanceof NotionPageIncompleteException) return "notion_page_incomplete";
        // API 응답 reason(download_failed/upload_failed/timeout)과 동일 문자열을 쓴다
        if (e instanceof NotionImageRelocationException relocation) return relocation.getReason();
        if (e instanceof NotionApiException) return "notion_api_error";
        if (e instanceof ConnectionNotFoundException) return "connection_not_found";
        if (e instanceof NotionPageNotFoundException) return "page_not_found";
        if (e instanceof ConnectionAccessDeniedException) return "access_denied";
        if (e instanceof NotionPageSizeLimitExceededException) return "notion_page_size_exceeded";
        // API 응답 code(NOTION_PAGE_EMPTY / STORAGE_FAILED)와 같은 사실을 같은 이름으로 (DEV-471)
        if (e instanceof EmptyNotionPageException) return "notion_page_empty";
        if (e instanceof S3UploadException) return "storage_failed";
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
