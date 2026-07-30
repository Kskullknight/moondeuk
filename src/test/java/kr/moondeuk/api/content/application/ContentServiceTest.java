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
import kr.moondeuk.api.connection.exception.NotionPageIncompleteException;
import kr.moondeuk.api.connection.exception.NotionPageNotFoundException;
import kr.moondeuk.api.connection.infrastructure.notion.NotionApiClient;
import kr.moondeuk.api.connection.infrastructure.notion.NotionPageMarkdown;
import kr.moondeuk.api.connection.infrastructure.notion.NotionPageNode;
import kr.moondeuk.api.connection.infrastructure.notion.NotionWorkspaceInfo;
import kr.moondeuk.api.content.application.dto.PresignedUpload;
import kr.moondeuk.api.content.domain.Content;
import kr.moondeuk.api.content.domain.FileType;
import kr.moondeuk.api.content.domain.UploadLimitPolicy;
import kr.moondeuk.api.content.exception.EmptyNotionPageException;
import kr.moondeuk.api.content.exception.EmptyUploadedFileException;
import kr.moondeuk.api.content.exception.FileNotUploadedException;
import kr.moondeuk.api.content.exception.FileSizeLimitExceededException;
import kr.moondeuk.api.content.exception.NotionPageSizeLimitExceededException;
import kr.moondeuk.api.content.exception.UnsupportedFileTypeException;
import kr.moondeuk.api.content.infrastructure.S3.S3ContentWriter;
import kr.moondeuk.api.content.infrastructure.S3.S3UploadUrlIssuer;
import kr.moondeuk.api.content.repository.ContentRepository;
import kr.moondeuk.api.shared.analytics.PostHogAnalytics;
import kr.moondeuk.api.shared.analytics.PostHogProperties;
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

    static final long SOURCE_SIZE_LIMIT = 4_718_592L;

    InMemoryContentRepository contentRepository;
    FakeS3ContentWriter s3ContentWriter;
    FakeS3UploadUrlIssuer uploadUrlIssuer;
    InMemoryConnectionRepository connectionRepository;
    InMemoryPageRepository pageRepository;
    StubNotionApiClient notionApiClient;
    ContentService contentService;
    NotionPageReader notionPageReader;
    RecordingAnalytics analytics;

    NotionConnection connection;

    @BeforeEach
    void setUp() {
        contentRepository = new InMemoryContentRepository();
        s3ContentWriter = new FakeS3ContentWriter();
        connectionRepository = new InMemoryConnectionRepository();
        pageRepository = new InMemoryPageRepository();
        notionApiClient = new StubNotionApiClient();
        uploadUrlIssuer = new FakeS3UploadUrlIssuer();
        analytics = new RecordingAnalytics();
        notionPageReader = new NotionPageReader(connectionRepository, pageRepository, notionApiClient);
        contentService = new ContentService(contentRepository, s3ContentWriter, uploadUrlIssuer, notionPageReader,
                analytics, new UploadLimitPolicy(SOURCE_SIZE_LIMIT));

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
            assertThat(content.getNotionPageId()).isEqualTo("page-1");
            assertThat(contentRepository.findById(content.getId())).isPresent();
        }

        @Test
        void 노션_업로드_키는_페이지_ID로_만들어진다() {
            // given
            notionApiClient.markdown = "# 내용";

            // when
            contentService.uploadNotionPage("member-1", connection.getId(), "page-1");

            // then
            assertThat(s3ContentWriter.lastKey).isEqualTo("member-1/notion/page-1.md");
        }

        @Test
        void 다른_페이지는_다른_키에_올라간다() {
            // given
            pageRepository.replaceAllForConnection(connection.getId(), List.of(
                    NotionPage.of(connection.getId(), "page-1", null, "공부 노트"),
                    NotionPage.of(connection.getId(), "page-2", null, "다른 노트")));
            notionApiClient.markdown = "# 내용";

            // when
            contentService.uploadNotionPage("member-1", connection.getId(), "page-1");
            String firstKey = s3ContentWriter.lastKey;
            contentService.uploadNotionPage("member-1", connection.getId(), "page-2");

            // then
            assertThat(firstKey).isEqualTo("member-1/notion/page-1.md");
            assertThat(s3ContentWriter.lastKey).isEqualTo("member-1/notion/page-2.md");
        }

        @Test
        void 같은_노션_페이지를_다시_업로드하면_기존_file을_재사용하고_새_레코드를_만들지_않는다() {
            // given
            notionApiClient.markdown = "# v1";
            Content first = contentService.uploadNotionPage("member-1", connection.getId(), "page-1");

            // when
            Content second = contentService.uploadNotionPage("member-1", connection.getId(), "page-1");

            // then
            assertThat(second.getId()).isEqualTo(first.getId());
            assertThat(contentRepository.count()).isEqualTo(1);
        }

        @Test
        void 재업로드하면_같은_S3_키에_최신_마크다운을_덮어쓴다() {
            // given
            notionApiClient.markdown = "# v1";
            contentService.uploadNotionPage("member-1", connection.getId(), "page-1");
            String firstKey = s3ContentWriter.lastKey;
            notionApiClient.markdown = "# v2 최신 내용";

            // when
            contentService.uploadNotionPage("member-1", connection.getId(), "page-1");

            // then
            assertThat(s3ContentWriter.lastKey).isEqualTo(firstKey);
            assertThat(s3ContentWriter.lastKey).isEqualTo("member-1/notion/page-1.md");
            assertThat(s3ContentWriter.lastContent).isEqualTo("# v2 최신 내용");
        }

        @Test
        void 재업로드하면_fileSize가_최신_내용_기준으로_갱신된다() {
            // given
            notionApiClient.markdown = "# v1";
            contentService.uploadNotionPage("member-1", connection.getId(), "page-1");
            notionApiClient.markdown = "# v2 훨씬 더 길어진 최신 내용";

            // when
            Content updated = contentService.uploadNotionPage("member-1", connection.getId(), "page-1");

            // then
            assertThat(updated.getFileSize())
                    .isEqualTo("# v2 훨씬 더 길어진 최신 내용".getBytes(java.nio.charset.StandardCharsets.UTF_8).length);
        }

        @Test
        void 동시_중복_요청으로_유니크_제약에_걸리면_기존_file을_반환해_멱등하게_응답한다() {
            // given — 승자가 이미 저장했지만 패자의 첫 조회는 커밋 전이라 빈 결과를 보는 레이스
            notionApiClient.markdown = "# v1";
            Content winner = contentService.uploadNotionPage("member-1", connection.getId(), "page-1");
            contentRepository.simulateRaceOnce = true;

            // when
            Content result = contentService.uploadNotionPage("member-1", connection.getId(), "page-1");

            // then
            assertThat(result.getId()).isEqualTo(winner.getId());
            assertThat(contentRepository.count()).isEqualTo(1);
        }

        @Test
        void 재업로드해도_name과_createdAt은_최초_값을_유지한다() {
            // given
            notionApiClient.markdown = "# v1";
            Content first = contentService.uploadNotionPage("member-1", connection.getId(), "page-1");
            pageRepository.replaceAllForConnection(connection.getId(), List.of(
                    NotionPage.of(connection.getId(), "page-1", null, "바뀐 제목")));

            // when
            Content second = contentService.uploadNotionPage("member-1", connection.getId(), "page-1");

            // then
            assertThat(second.getName()).isEqualTo("공부 노트");
            assertThat(second.getCreatedAt()).isEqualTo(first.getCreatedAt());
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

        @Test
        void 빈_페이지면_EmptyNotionPageException을_던지고_S3에_올리지_않는다() {
            // given
            notionApiClient.markdown = "";

            // when & then
            assertThatThrownBy(() -> contentService.uploadNotionPage("member-1", connection.getId(), "page-1"))
                    .isInstanceOf(EmptyNotionPageException.class);
            assertThat(s3ContentWriter.lastKey).isNull();
        }

        @Test
        void 공백만_있는_페이지도_EmptyNotionPageException을_던진다() {
            // given
            notionApiClient.markdown = "  \n\n  ";

            // when & then
            assertThatThrownBy(() -> contentService.uploadNotionPage("member-1", connection.getId(), "page-1"))
                    .isInstanceOf(EmptyNotionPageException.class);
        }

        @Test
        void 자리표시자_태그만_남은_페이지도_EmptyNotionPageException을_던진다() {
            // given - 북마크·임베드만 있는 페이지는 <unknown/>·<empty-block/>만 남는다
            notionApiClient.markdown = "<unknown url=\"https://notion.com/abc#def\"/>\n<empty-block/>";

            // when & then - 자리표시자는 내용이 아니므로 학습할 것이 없다
            assertThatThrownBy(() -> contentService.uploadNotionPage("member-1", connection.getId(), "page-1"))
                    .isInstanceOf(EmptyNotionPageException.class);
            assertThat(s3ContentWriter.lastKey).isNull();
        }

        @Test
        void 채워_넣지_못한_블록이_남으면_NotionPageIncompleteException을_던지고_S3에_올리지_않는다() {
            // given - 결손된 자료를 정상 문서로 저장하면 그 상태로 퀴즈가 만들어진다
            notionApiClient.markdown = "앞부분<unknown url=\"https://notion.com/abc#def\"/>";
            notionApiClient.unresolvedBlocks = List.of(
                    new NotionPageMarkdown.UnresolvedBlock("block-1", "https://notion.com/abc#def"));

            // when & then
            assertThatThrownBy(() -> contentService.uploadNotionPage("member-1", connection.getId(), "page-1"))
                    .isInstanceOf(NotionPageIncompleteException.class)
                    .extracting(e -> ((NotionPageIncompleteException) e).getInaccessibleUrls())
                    .isEqualTo(List.of("https://notion.com/abc#def"));
            assertThat(s3ContentWriter.lastKey).isNull();
        }

        @Test
        void 불완전한_페이지_실패는_분석_이벤트에_사유로_남는다() {
            // given
            notionApiClient.unresolvedBlocks = List.of(
                    new NotionPageMarkdown.UnresolvedBlock("block-1", null));

            // when & then
            assertThatThrownBy(() -> contentService.uploadNotionPage("member-1", connection.getId(), "page-1"))
                    .isInstanceOf(NotionPageIncompleteException.class);
            assertThat(analytics.events).contains("notion_import_failed");
            assertThat(analytics.lastReason).isEqualTo("notion_page_incomplete");
        }

        @Test
        void 빈_페이지로_재업로드하면_기존_S3_객체와_file_레코드가_보존된다() {
            // given
            notionApiClient.markdown = "# v1";
            Content first = contentService.uploadNotionPage("member-1", connection.getId(), "page-1");
            long firstSize = first.getFileSize();
            notionApiClient.markdown = "";

            // when & then
            assertThatThrownBy(() -> contentService.uploadNotionPage("member-1", connection.getId(), "page-1"))
                    .isInstanceOf(EmptyNotionPageException.class);
            assertThat(s3ContentWriter.lastContent).isEqualTo("# v1");
            Content preserved = contentRepository.findById(first.getId()).orElseThrow();
            assertThat(preserved.getFileSize()).isEqualTo(firstSize);
            assertThat(preserved.getUrl()).isEqualTo(first.getUrl());
        }

        @Test
        void 한도를_넘는_페이지면_NotionPageSizeLimitExceededException을_던지고_S3에_올리지_않는다() {
            // given
            notionApiClient.markdown = "a".repeat((int) SOURCE_SIZE_LIMIT + 1);

            // when & then
            assertThatThrownBy(() -> contentService.uploadNotionPage("member-1", connection.getId(), "page-1"))
                    .isInstanceOf(NotionPageSizeLimitExceededException.class)
                    .satisfies(e -> {
                        NotionPageSizeLimitExceededException ex = (NotionPageSizeLimitExceededException) e;
                        assertThat(ex.actualBytes()).isEqualTo(SOURCE_SIZE_LIMIT + 1);
                        assertThat(ex.limitBytes()).isEqualTo(SOURCE_SIZE_LIMIT);
                    });
            assertThat(s3ContentWriter.lastKey).isNull();
        }

        @Test
        void 한도와_같은_크기의_페이지는_정상_업로드된다() {
            // given
            notionApiClient.markdown = "a".repeat((int) SOURCE_SIZE_LIMIT);

            // when
            Content content = contentService.uploadNotionPage("member-1", connection.getId(), "page-1");

            // then
            assertThat(content.getFileSize()).isEqualTo(SOURCE_SIZE_LIMIT);
        }

        @Test
        void 한도를_넘는_페이지로_재업로드하면_기존_S3_객체와_file_레코드가_보존된다() {
            // given
            notionApiClient.markdown = "# v1";
            Content first = contentService.uploadNotionPage("member-1", connection.getId(), "page-1");
            long firstSize = first.getFileSize();
            notionApiClient.markdown = "a".repeat((int) SOURCE_SIZE_LIMIT + 1);

            // when & then
            assertThatThrownBy(() -> contentService.uploadNotionPage("member-1", connection.getId(), "page-1"))
                    .isInstanceOf(NotionPageSizeLimitExceededException.class);
            assertThat(s3ContentWriter.lastContent).isEqualTo("# v1");
            Content preserved = contentRepository.findById(first.getId()).orElseThrow();
            assertThat(preserved.getFileSize()).isEqualTo(firstSize);
            assertThat(preserved.getUrl()).isEqualTo(first.getUrl());
        }

        @Test
        void 한도를_넘는_페이지_실패는_notion_page_size_exceeded_사유로_기록된다() {
            // given
            notionApiClient.markdown = "a".repeat((int) SOURCE_SIZE_LIMIT + 1);

            // when & then
            assertThatThrownBy(() -> contentService.uploadNotionPage("member-1", connection.getId(), "page-1"))
                    .isInstanceOf(NotionPageSizeLimitExceededException.class);
            assertThat(analytics.events).contains("notion_import_failed");
            assertThat(analytics.lastReason).isEqualTo("notion_page_size_exceeded");
        }
    }

    @Nested
    class 파일_업로드_프리사인드 {

        @Test
        void presign은_PUT_URL과_contentId를_발급하고_DB에_저장하지_않는다() {
            // when
            PresignedUpload result = contentService.presignUpload("member-1", "note.md", "text/markdown", 1024L);

            // then
            assertThat(result.contentId()).isNotBlank();
            assertThat(result.uploadUrl()).isEqualTo(uploadUrlIssuer.lastPresignedUrl);
            assertThat(result.expiresInSeconds()).isEqualTo(300);
            assertThat(uploadUrlIssuer.lastKey)
                    .startsWith("member-1/file/")
                    .contains(result.contentId())
                    .endsWith("-note.md");
            assertThat(contentRepository.findById(result.contentId())).isEmpty();
        }

        @Test
        void 같은_이름을_두_번_presign하면_contentId가_달라_다른_키가_발급된다() {
            // when
            contentService.presignUpload("member-1", "note.md", "text/markdown", 1024L);
            String firstKey = uploadUrlIssuer.lastKey;
            contentService.presignUpload("member-1", "note.md", "text/markdown", 1024L);

            // then
            assertThat(uploadUrlIssuer.lastKey).isNotEqualTo(firstKey);
        }

        @Test
        void presign은_지원하지_않는_확장자면_UnsupportedFileTypeException을_던진다() {
            // when & then
            assertThatThrownBy(() -> contentService.presignUpload("member-1", "note.txt", "text/plain", 1024L))
                    .isInstanceOf(UnsupportedFileTypeException.class);
        }

        @Test
        void presign은_fileSize가_한도를_넘으면_FileSizeLimitExceededException을_던진다() {
            // when & then
            assertThatThrownBy(() ->
                    contentService.presignUpload("member-1", "doc.pdf", "application/pdf", SOURCE_SIZE_LIMIT + 1))
                    .isInstanceOf(FileSizeLimitExceededException.class)
                    .satisfies(e -> {
                        FileSizeLimitExceededException ex = (FileSizeLimitExceededException) e;
                        assertThat(ex.actualBytes()).isEqualTo(SOURCE_SIZE_LIMIT + 1);
                        assertThat(ex.limitBytes()).isEqualTo(SOURCE_SIZE_LIMIT);
                    });
        }

        @Test
        void presign은_fileSize가_한도와_같으면_정상_발급한다() {
            // when
            PresignedUpload result = contentService.presignUpload("member-1", "doc.pdf", "application/pdf", SOURCE_SIZE_LIMIT);

            // then
            assertThat(result.contentId()).isNotBlank();
        }

        @Test
        void presign은_fileSize가_없으면_IllegalArgumentException을_던진다() {
            // when & then
            assertThatThrownBy(() ->
                    contentService.presignUpload("member-1", "doc.pdf", "application/pdf", null))
                    .isInstanceOf(IllegalArgumentException.class);
        }

        @Test
        void presign은_fileSize가_0이면_IllegalArgumentException을_던진다() {
            // when & then
            assertThatThrownBy(() ->
                    contentService.presignUpload("member-1", "doc.pdf", "application/pdf", 0L))
                    .isInstanceOf(IllegalArgumentException.class);
        }

        @Test
        void complete는_S3에_객체가_있으면_실제size로_file을_저장한다() {
            // given
            PresignedUpload issued = contentService.presignUpload("member-1", "doc.pdf", "application/pdf", 1024L);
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
        void complete는_presign과_같은_키를_재계산해_검증한다() {
            // given
            PresignedUpload issued = contentService.presignUpload("member-1", "doc.pdf", "application/pdf", 1024L);
            String presignedKey = uploadUrlIssuer.lastKey;
            uploadUrlIssuer.markUploaded(presignedKey, 4096L);

            // when
            contentService.completeUpload("member-1", issued.contentId(), "doc.pdf");

            // then
            assertThat(uploadUrlIssuer.lastVerifiedKey).isEqualTo(presignedKey);
        }

        @Test
        void complete는_S3에_객체가_없으면_FileNotUploadedException을_던진다() {
            // given
            PresignedUpload issued = contentService.presignUpload("member-1", "doc.pdf", "application/pdf", 1024L);

            // when & then
            assertThatThrownBy(() ->
                    contentService.completeUpload("member-1", issued.contentId(), "doc.pdf"))
                    .isInstanceOf(FileNotUploadedException.class);
        }

        @Test
        void complete는_업로드된_객체가_0바이트면_EmptyUploadedFileException을_던지고_file을_저장하지_않는다() {
            // given
            PresignedUpload issued = contentService.presignUpload("member-1", "doc.pdf", "application/pdf", 1024L);
            uploadUrlIssuer.markUploaded(uploadUrlIssuer.lastKey, 0L);

            // when & then
            assertThatThrownBy(() ->
                    contentService.completeUpload("member-1", issued.contentId(), "doc.pdf"))
                    .isInstanceOf(EmptyUploadedFileException.class);
            assertThat(contentRepository.findById(issued.contentId())).isEmpty();
            assertThat(uploadUrlIssuer.deletedKeys).contains(uploadUrlIssuer.lastKey);
        }

        @Test
        void presign은_fileSize를_서명_contentLength로_바인딩한다() {
            // when
            contentService.presignUpload("member-1", "doc.pdf", "application/pdf", 2048L);

            // then
            assertThat(uploadUrlIssuer.lastContentLength).isEqualTo(2048L);
        }

        @Test
        void complete는_실제_크기가_한도를_넘으면_예외를_던지고_객체를_삭제하며_file을_저장하지_않는다() {
            // given: presign은 정상 크기로 통과했지만 실제로는 한도 초과 객체가 올라온 경우
            PresignedUpload issued = contentService.presignUpload("member-1", "doc.pdf", "application/pdf", 1024L);
            String key = uploadUrlIssuer.lastKey;
            uploadUrlIssuer.markUploaded(key, SOURCE_SIZE_LIMIT + 1);

            // when & then
            assertThatThrownBy(() ->
                    contentService.completeUpload("member-1", issued.contentId(), "doc.pdf"))
                    .isInstanceOf(FileSizeLimitExceededException.class)
                    .satisfies(e -> {
                        FileSizeLimitExceededException ex = (FileSizeLimitExceededException) e;
                        assertThat(ex.actualBytes()).isEqualTo(SOURCE_SIZE_LIMIT + 1);
                        assertThat(ex.limitBytes()).isEqualTo(SOURCE_SIZE_LIMIT);
                    });
            assertThat(contentRepository.findById(issued.contentId())).isEmpty();
            assertThat(uploadUrlIssuer.deletedKeys).contains(key);
        }

        @Test
        void complete는_한도와_같은_실제_크기면_정상_저장한다() {
            // given
            PresignedUpload issued = contentService.presignUpload("member-1", "doc.pdf", "application/pdf", 1024L);
            uploadUrlIssuer.markUploaded(uploadUrlIssuer.lastKey, SOURCE_SIZE_LIMIT);

            // when
            Content content = contentService.completeUpload("member-1", issued.contentId(), "doc.pdf");

            // then
            assertThat(content.getFileSize()).isEqualTo(SOURCE_SIZE_LIMIT);
            assertThat(uploadUrlIssuer.deletedKeys).isEmpty();
        }

        @Test
        void complete는_객체_삭제가_실패해도_크기_초과_예외를_유지하고_file을_저장하지_않는다() {
            // given
            PresignedUpload issued = contentService.presignUpload("member-1", "doc.pdf", "application/pdf", 1024L);
            uploadUrlIssuer.markUploaded(uploadUrlIssuer.lastKey, SOURCE_SIZE_LIMIT + 1);
            uploadUrlIssuer.deleteFailure = true;

            // when & then
            assertThatThrownBy(() ->
                    contentService.completeUpload("member-1", issued.contentId(), "doc.pdf"))
                    .isInstanceOf(FileSizeLimitExceededException.class);
            assertThat(contentRepository.findById(issued.contentId())).isEmpty();
        }

        @Test
        void complete는_객체_삭제가_실패해도_빈_파일_예외를_유지하고_file을_저장하지_않는다() {
            // given
            PresignedUpload issued = contentService.presignUpload("member-1", "doc.pdf", "application/pdf", 1024L);
            uploadUrlIssuer.markUploaded(uploadUrlIssuer.lastKey, 0L);
            uploadUrlIssuer.deleteFailure = true;

            // when & then
            assertThatThrownBy(() ->
                    contentService.completeUpload("member-1", issued.contentId(), "doc.pdf"))
                    .isInstanceOf(EmptyUploadedFileException.class);
            assertThat(contentRepository.findById(issued.contentId())).isEmpty();
        }
    }

    static final class RecordingAnalytics extends PostHogAnalytics {
        final List<String> events = new ArrayList<>();
        String lastReason;

        RecordingAnalytics() {
            super(java.util.Optional.empty(), new PostHogProperties(null, "h", "test"));
        }

        @Override
        public void notionImportCompleted(String m) {
            events.add("notion_import_completed");
        }

        @Override
        public void notionImportFailed(String m, String reason) {
            events.add("notion_import_failed");
            lastReason = reason;
        }
    }

    static class InMemoryContentRepository implements ContentRepository {

        private final Map<String, Content> store = new HashMap<>();

        // true면 다음 findByMemberIdAndNotionPageId 1회가 빈 결과를 반환 — 동시 요청의 커밋 전 조회 레이스 재현
        boolean simulateRaceOnce;

        @Override
        public Content save(Content content) {
            // DB의 UNIQUE (member_id, notion_page_id)를 흉내 낸다 — 다른 id로 같은 조합이면 위반
            boolean duplicated = content.getNotionPageId() != null && store.values().stream()
                    .anyMatch(c -> !c.getId().equals(content.getId())
                            && c.getMemberId().equals(content.getMemberId())
                            && content.getNotionPageId().equals(c.getNotionPageId()));
            if (duplicated) {
                throw new org.springframework.dao.DataIntegrityViolationException("uk_file_member_notion_page");
            }
            store.put(content.getId(), content);
            return content;
        }

        @Override
        public Optional<Content> findById(String id) {
            return Optional.ofNullable(store.get(id));
        }

        @Override
        public Optional<Content> findByMemberIdAndNotionPageId(String memberId, String notionPageId) {
            if (simulateRaceOnce) {
                simulateRaceOnce = false;
                return Optional.empty();
            }
            return store.values().stream()
                    .filter(c -> memberId.equals(c.getMemberId()) && notionPageId.equals(c.getNotionPageId()))
                    .findFirst();
        }

        int count() {
            return store.size();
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
        String lastVerifiedKey;
        Long lastContentLength;
        final List<String> deletedKeys = new ArrayList<>();
        boolean deleteFailure;
        private final Map<String, Long> uploaded = new HashMap<>();

        void markUploaded(String key, long size) {
            uploaded.put(key, size);
        }

        @Override
        public String presignPut(String key, String contentType, long contentLength, Duration expiry) {
            lastKey = key;
            lastContentLength = contentLength;
            lastPresignedUrl = "https://test-bucket.s3.us-east-1.amazonaws.com/" + key + "?sig=fake";
            return lastPresignedUrl;
        }

        @Override
        public UploadedObject verifyUploaded(String key) {
            lastVerifiedKey = key;
            Long size = uploaded.get(key);
            if (size == null) {
                throw new kr.moondeuk.api.content.exception.FileNotUploadedException(key);
            }
            return new UploadedObject(size, "https://test-bucket.s3.us-east-1.amazonaws.com/" + key);
        }

        @Override
        public void deleteUploaded(String key) {
            if (deleteFailure) {
                throw new RuntimeException("delete failed");
            }
            deletedKeys.add(key);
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
        List<NotionPageMarkdown.UnresolvedBlock> unresolvedBlocks = List.of();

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
        public NotionPageMarkdown fetchPageMarkdown(String accessToken, String notionPageId) {
            if (error != null) {
                throw error;
            }
            return new NotionPageMarkdown(markdown, unresolvedBlocks);
        }
    }
}
