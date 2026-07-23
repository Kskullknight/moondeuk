package kr.moondeuk.api.content.application;

import kr.moondeuk.api.connection.application.NotionPageReader;
import kr.moondeuk.api.content.application.dto.PresignedUpload;
import kr.moondeuk.api.content.domain.Content;
import kr.moondeuk.api.content.domain.FileSource;
import kr.moondeuk.api.content.domain.FileType;
import kr.moondeuk.api.content.infrastructure.S3.S3ContentWriter;
import kr.moondeuk.api.content.infrastructure.S3.S3UploadUrlIssuer;
import kr.moondeuk.api.content.repository.ContentRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.UUID;

// 콘텐츠(노션 페이지 마크다운·업로드 파일)를 S3에 저장하고 file 레코드로 추적한다.
// review는 여기서 만든 fileId를 소비해 문제를 생성한다(업로드 책임은 content 소유).
@Service
@RequiredArgsConstructor
public class ContentService {

    private static final String MARKDOWN_CONTENT_TYPE = "text/markdown";
    private static final Duration UPLOAD_URL_EXPIRY = Duration.ofMinutes(5);

    private final ContentRepository contentRepository;
    private final S3ContentWriter s3ContentWriter;
    private final S3UploadUrlIssuer uploadUrlIssuer;
    private final NotionPageReader notionPageReader;

    // 노션 페이지를 서버가 직접 fetch해 마크다운으로 S3에 저장한다.
    public Content uploadNotionPage(String memberId, String connectionId, String notionPageId) {
        // TODO: 노션 페이지가 서버의 힙에 저장됨
        NotionPageReader.NotionPageContent page = notionPageReader.fetchPageMarkdown(memberId, connectionId, notionPageId);

        String contentId = UUID.randomUUID().toString();
        String key = Content.generateKey(memberId, contentId, FileSource.NOTION, page.title(), FileType.MD);
        long size = page.markdown().getBytes(StandardCharsets.UTF_8).length;

        String url = s3ContentWriter.upload(key, page.markdown(), MARKDOWN_CONTENT_TYPE);

        Content content = Content.create(contentId, memberId, page.title(), FileType.MD, size, url);
        return contentRepository.save(content);
    }

    // 클라이언트 직접 업로드용 프리사인드 PUT URL을 발급한다. 이 시점엔 DB에 저장하지 않는다.
    public PresignedUpload presignUpload(String memberId, String fileName, String contentType) {
        FileType fileType = FileType.from(fileName);
        String baseName = fileName.substring(0, fileName.lastIndexOf('.'));

        String contentId = UUID.randomUUID().toString();
        String key = Content.generateKey(memberId, contentId, FileSource.FILE, baseName, fileType);

        String uploadUrl = uploadUrlIssuer.presignPut(key, contentType, UPLOAD_URL_EXPIRY);

        return new PresignedUpload(contentId, uploadUrl, UPLOAD_URL_EXPIRY.toSeconds());
    }

    // 클라이언트가 S3에 올린 뒤 호출. S3에 실제로 있는지 확인하고 있으면 file 레코드를 생성한다.
    public Content completeUpload(String memberId, String contentId, String fileName) {
        FileType fileType = FileType.from(fileName);
        String baseName = fileName.substring(0, fileName.lastIndexOf('.'));

        String key = Content.generateKey(memberId, contentId, FileSource.FILE, baseName, fileType);
        S3UploadUrlIssuer.UploadedObject uploaded = uploadUrlIssuer.verifyUploaded(key);

        Content content = Content.create(contentId, memberId, fileName, fileType,
                uploaded.size(), uploaded.url());
        return contentRepository.save(content);
    }
}
