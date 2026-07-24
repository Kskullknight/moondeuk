package kr.moondeuk.api.content.application;

import kr.moondeuk.api.connection.application.NotionPageReader;
import kr.moondeuk.api.connection.domain.NotionConnection;
import kr.moondeuk.api.connection.domain.NotionPage;
import kr.moondeuk.api.connection.repository.NotionConnectionRepository;
import kr.moondeuk.api.connection.repository.NotionPageRepository;
import kr.moondeuk.api.connection.exception.ConnectionAccessDeniedException;
import kr.moondeuk.api.connection.exception.ConnectionNotFoundException;
import kr.moondeuk.api.connection.exception.ConnectionRevokedException;
import kr.moondeuk.api.connection.exception.NotionUnauthorizedException;
import kr.moondeuk.api.connection.exception.NotionPageNotFoundException;
import kr.moondeuk.api.connection.infrastructure.notion.NotionApiClient;
import kr.moondeuk.api.connection.infrastructure.notion.NotionPageNode;
import kr.moondeuk.api.connection.infrastructure.notion.NotionWorkspaceInfo;
import kr.moondeuk.api.content.application.dto.PresignedUpload;
import kr.moondeuk.api.content.domain.Content;
import kr.moondeuk.api.content.domain.FileType;
import kr.moondeuk.api.content.exception.FileNotUploadedException;
import kr.moondeuk.api.content.exception.UnsupportedFileTypeException;
import kr.moondeuk.api.content.infrastructure.S3.S3ContentWriter;
import kr.moondeuk.api.content.infrastructure.S3.S3UploadUrlIssuer;
import kr.moondeuk.api.content.repository.ContentRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ContentServiceTest {

    InMemoryContentRepository contentRepository;
    FakeS3ContentWriter s3ContentWriter;
    FakeS3UploadUrlIssuer uploadUrlIssuer;
    InMemoryConnectionRepository connectionRepository;
    InMemoryPageRepository pageRepository;
    StubNotionApiClient notionApiClient;
    ContentService contentService;
    NotionPageReader notionPageReader;

    NotionConnection connection;

    @BeforeEach
    void setUp() {
        contentRepository = new InMemoryContentRepository();
        s3ContentWriter = new FakeS3ContentWriter();
        connectionRepository = new InMemoryConnectionRepository();
        pageRepository = new InMemoryPageRepository();
        notionApiClient = new StubNotionApiClient();
        uploadUrlIssuer = new FakeS3UploadUrlIssuer();
        notionPageReader = new NotionPageReader(connectionRepository, pageRepository, notionApiClient);
        contentService = new ContentService(contentRepository, s3ContentWriter, uploadUrlIssuer, notionPageReader);

        connection = connectionRepository.save(
                NotionConnection.connect("member-1", "ws-1", "워크스페이스", "bot-1", "token-1"));
        pageRepository.replaceAllForConnection(connection.getId(), List.of(
                NotionPage.of(connection.getId(), "page-1", null, "공부 노트")));
    }

    @Nested
    class 노션_페이지_업로드 {

        @Test
        void 마크다운을_S3에_올리고_MD_타입_file을_저장한다() {
            // given
            notionApiClient.markdown = "# 공부 노트\n\n내용";

            // when
            Content content = contentService.uploadNotionPage("member-1", connection.getId(), "page-1");

            // then
            assertThat(content.getMemberId()).isEqualTo("member-1");
            assertThat(content.getName()).isEqualTo("공부 노트");
            assertThat(content.getFileType()).isEqualTo(FileType.MD);
            assertThat(content.getUrl()).isEqualTo(s3ContentWriter.lastUrl);
            assertThat(s3ContentWriter.lastKey).startsWith("member-1/notion/").endsWith(".md");
            assertThat(s3ContentWriter.lastContent).isEqualTo("# 공부 노트\n\n내용");
            assertThat(contentRepository.findById(content.getId())).isPresent();
        }

        @Test
        void 없는_커넥션이면_ConnectionNotFoundException을_던진다() {
            // when & then
            assertThatThrownBy(() -> contentService.uploadNotionPage("member-1", "unknown", "page-1"))
                    .isInstanceOf(ConnectionNotFoundException.class);
        }

        @Test
        void 타인의_커넥션이면_ConnectionAccessDeniedException을_던진다() {
            // when & then
            assertThatThrownBy(() -> contentService.uploadNotionPage("member-2", connection.getId(), "page-1"))
                    .isInstanceOf(ConnectionAccessDeniedException.class);
        }

        @Test
        void 노션이_401을_주면_ConnectionRevokedException을_던진다() {
            // given
            notionApiClient.error = new NotionUnauthorizedException();

            // when & then
            assertThatThrownBy(() -> contentService.uploadNotionPage("member-1", connection.getId(), "page-1"))
                    .isInstanceOf(ConnectionRevokedException.class);
        }

        @Test
        void 캐시에_없는_페이지면_NotionPageNotFoundException을_던진다() {
            // when & then
            assertThatThrownBy(() -> contentService.uploadNotionPage("member-1", connection.getId(), "ghost"))
                    .isInstanceOf(NotionPageNotFoundException.class);
        }
    }

    @Nested
    class 파일_업로드_프리사인드 {

        @Test
        void presign은_PUT_URL과_contentId를_발급하고_DB에_저장하지_않는다() {
            // when
            PresignedUpload result = contentService.presignUpload("member-1", "note.md", "text/markdown");

            // then
            assertThat(result.contentId()).isNotBlank();
            assertThat(result.uploadUrl()).isEqualTo(uploadUrlIssuer.lastPresignedUrl);
            assertThat(result.expiresInSeconds()).isEqualTo(300);
            assertThat(uploadUrlIssuer.lastKey)
                    .startsWith("member-1/file/")
                    .endsWith("-note.md");
            assertThat(contentRepository.findById(result.contentId())).isEmpty();
        }

        @Test
        void presign은_지원하지_않는_확장자면_UnsupportedFileTypeException을_던진다() {
            // when & then
            assertThatThrownBy(() -> contentService.presignUpload("member-1", "note.txt", "text/plain"))
                    .isInstanceOf(UnsupportedFileTypeException.class);
        }

        @Test
        void complete는_S3에_객체가_있으면_실제size로_file을_저장한다() {
            // given
            PresignedUpload issued = contentService.presignUpload("member-1", "doc.pdf", "application/pdf");
            uploadUrlIssuer.markUploaded(uploadUrlIssuer.lastKey, 4096L);

            // when
            Content content = contentService.completeUpload("member-1", issued.contentId(), "doc.pdf");

            // then
            assertThat(content.getId()).isEqualTo(issued.contentId());
            assertThat(content.getName()).isEqualTo("doc.pdf");
            assertThat(content.getFileType()).isEqualTo(FileType.PDF);
            assertThat(content.getFileSize()).isEqualTo(4096L);
            assertThat(content.getMemberId()).isEqualTo("member-1");
            assertThat(contentRepository.findById(content.getId())).isPresent();
        }

        @Test
        void complete는_S3에_객체가_없으면_FileNotUploadedException을_던진다() {
            // given
            PresignedUpload issued = contentService.presignUpload("member-1", "doc.pdf", "application/pdf");

            // when & then
            assertThatThrownBy(() ->
                    contentService.completeUpload("member-1", issued.contentId(), "doc.pdf"))
                    .isInstanceOf(FileNotUploadedException.class);
        }
    }

    static class InMemoryContentRepository implements ContentRepository {

        private final Map<String, Content> store = new HashMap<>();

        @Override
        public Content save(Content content) {
            store.put(content.getId(), content);
            return content;
        }

        @Override
        public Optional<Content> findById(String id) {
            return Optional.ofNullable(store.get(id));
        }
    }

    static class FakeS3ContentWriter implements S3ContentWriter {

        String lastKey;
        String lastContent;
        String lastUrl;

        @Override
        public String upload(String key, String content, String contentType) {
            lastKey = key;
            lastContent = content;
            lastUrl = "https://test-bucket.s3.us-east-1.amazonaws.com/" + key;
            return lastUrl;
        }
    }

    static class FakeS3UploadUrlIssuer implements S3UploadUrlIssuer {

        String lastKey;
        String lastPresignedUrl;
        private final Map<String, Long> uploaded = new HashMap<>();

        void markUploaded(String key, long size) {
            uploaded.put(key, size);
        }

        @Override
        public String presignPut(String key, String contentType, Duration expiry) {
            lastKey = key;
            lastPresignedUrl = "https://test-bucket.s3.us-east-1.amazonaws.com/" + key + "?sig=fake";
            return lastPresignedUrl;
        }

        @Override
        public UploadedObject verifyUploaded(String key) {
            Long size = uploaded.get(key);
            if (size == null) {
                throw new kr.moondeuk.api.content.exception.FileNotUploadedException(key);
            }
            return new UploadedObject(size, "https://test-bucket.s3.us-east-1.amazonaws.com/" + key);
        }
    }

    static class InMemoryConnectionRepository implements NotionConnectionRepository {

        private final Map<String, NotionConnection> store = new HashMap<>();

        @Override
        public NotionConnection save(NotionConnection connection) {
            store.put(connection.getId(), connection);
            return connection;
        }

        @Override
        public Optional<NotionConnection> findById(String connectionId) {
            return Optional.ofNullable(store.get(connectionId));
        }

        @Override
        public Optional<NotionConnection> findByMemberIdAndWorkspaceId(String memberId, String workspaceId) {
            return Optional.empty();
        }

        @Override
        public List<NotionConnection> findAllByMemberId(String memberId) {
            return List.of();
        }

        @Override
        public int markSyncing(String connectionId) {
            return 0;
        }

        @Override
        public int markAllSyncingAsFailed() {
            return 0;
        }

        @Override
        public void delete(NotionConnection connection) {
            store.remove(connection.getId());
        }
    }

    static class InMemoryPageRepository implements NotionPageRepository {

        private final Map<String, List<NotionPage>> store = new HashMap<>();

        @Override
        public void replaceAllForConnection(String connectionId, List<NotionPage> pages) {
            store.put(connectionId, new ArrayList<>(pages));
        }

        @Override
        public List<NotionPage> findAllByConnectionId(String connectionId) {
            return store.getOrDefault(connectionId, List.of());
        }

        @Override
        public Optional<NotionPage> findByConnectionIdAndNotionPageId(String connectionId, String notionPageId) {
            return findAllByConnectionId(connectionId).stream()
                    .filter(p -> p.getNotionPageId().equals(notionPageId))
                    .findFirst();
        }

        @Override
        public void deleteAllForConnection(String connectionId) {
            store.remove(connectionId);
        }
    }

    static class StubNotionApiClient implements NotionApiClient {

        String markdown = "본문";
        RuntimeException error;

        @Override
        public NotionWorkspaceInfo exchangeCode(String code) {
            throw new UnsupportedOperationException();
        }

        @Override
        public List<NotionPageNode> searchAllPages(String accessToken) {
            return List.of();
        }

        @Override
        public List<NotionPageNode> searchPagesByQuery(String accessToken, String query) {
            return List.of();
        }

        @Override
        public String fetchPageMarkdown(String accessToken, String notionPageId) {
            if (error != null) {
                throw error;
            }
            return markdown;
        }
    }
}
