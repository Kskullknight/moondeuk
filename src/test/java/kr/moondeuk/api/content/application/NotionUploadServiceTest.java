package kr.moondeuk.api.content.application;

import kr.moondeuk.api.connection.application.NotionPageContentReader;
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
import kr.moondeuk.api.content.domain.Content;
import kr.moondeuk.api.content.domain.FileType;
import kr.moondeuk.api.content.domain.ImageDeliveryLimits;
import kr.moondeuk.api.content.domain.ImageType;
import kr.moondeuk.api.content.domain.NotionImage;
import kr.moondeuk.api.content.domain.UploadLimitPolicy;
import kr.moondeuk.api.content.exception.EmptyNotionPageException;
import kr.moondeuk.api.content.exception.NotionImageRelocationException;
import kr.moondeuk.api.content.exception.NotionPageSizeLimitExceededException;
import kr.moondeuk.api.content.exception.S3UploadException;
import kr.moondeuk.api.content.infrastructure.S3.S3ContentWriter;
import kr.moondeuk.api.content.infrastructure.image.FittedImage;
import kr.moondeuk.api.content.infrastructure.image.ImageFitter;
import kr.moondeuk.api.content.infrastructure.notion.NotionImageRelocator;
import kr.moondeuk.api.content.infrastructure.notion.RemoteImageDownloader;
import kr.moondeuk.api.content.repository.ContentRepository;
import kr.moondeuk.api.content.repository.NotionImageRepository;
import kr.moondeuk.api.content.application.dto.UploadedContent;
import kr.moondeuk.api.credit.application.CreditPricing;
import kr.moondeuk.api.review.generation.application.LlmInputTokenPolicy;
import kr.moondeuk.api.review.generation.exception.TokenCountException;
import kr.moondeuk.api.shared.analytics.PostHogAnalytics;
import kr.moondeuk.api.shared.analytics.PostHogProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class NotionUploadServiceTest {

    static final long SOURCE_SIZE_LIMIT = 4_718_592L;

    InMemoryContentRepository contentRepository;
    FakeS3ContentWriter s3ContentWriter;
    InMemoryConnectionRepository connectionRepository;
    InMemoryPageRepository pageRepository;
    StubNotionApiClient notionApiClient;
    NotionUploadService notionUploadService;
    NotionPageContentReader notionPageContentReader;
    RecordingAnalytics analytics;
    InMemoryNotionImageRepository notionImageRepository;
    FakeImageDownloader imageDownloader;
    LlmInputTokenPolicy tokenPolicy;

    NotionConnection connection;

    @BeforeEach
    void setUp() {
        contentRepository = new InMemoryContentRepository();
        s3ContentWriter = new FakeS3ContentWriter();
        connectionRepository = new InMemoryConnectionRepository();
        pageRepository = new InMemoryPageRepository();
        notionApiClient = new StubNotionApiClient();
        analytics = new RecordingAnalytics();
        notionImageRepository = new InMemoryNotionImageRepository();
        imageDownloader = new FakeImageDownloader();
        notionPageContentReader = new NotionPageContentReader(connectionRepository, pageRepository, notionApiClient);
        NotionImageRelocator relocator = new NotionImageRelocator(imageDownloader, new PassThroughFitter(),
                s3ContentWriter, new ImageDeliveryLimits(8000, 3_932_160L, 20));
        NotionUploadRecorder recorder = new NotionUploadRecorder(contentRepository, notionImageRepository);
        tokenPolicy = org.mockito.Mockito.mock(LlmInputTokenPolicy.class);
        // 운영 기본값 — 1크레딧 = 1만 토큰
        notionUploadService = new NotionUploadService(contentRepository, s3ContentWriter, notionPageContentReader,
                analytics, new UploadLimitPolicy(SOURCE_SIZE_LIMIT), relocator, recorder,
                tokenPolicy, new CreditPricing(10_000));

        connection = connectionRepository.save(
                NotionConnection.connect("member-1", "ws-1", "워크스페이스", "bot-1", "token-1"));
        pageRepository.replaceAllForConnection(connection.getId(), List.of(
                NotionPage.of(connection.getId(), "page-1", "공부 노트")));
    }

    @Nested
    class 노션_페이지_업로드 {

        @Test
        void 마크다운을_S3에_올리고_MD_타입_file을_저장한다() {
            // given
            notionApiClient.markdown = "# 공부 노트\n\n내용";

            // when
            Content content = notionUploadService.uploadNotionPage("member-1", connection.getId(), "page-1").content();

            // then
            assertThat(content.getMemberId()).isEqualTo("member-1");
            assertThat(content.getName()).isEqualTo("공부 노트");
            assertThat(content.getFileType()).isEqualTo(FileType.MD);
            assertThat(content.getUrl()).isEqualTo(s3ContentWriter.lastUrl);
            assertThat(s3ContentWriter.lastKey).startsWith("member/member-1/notion/").endsWith(".md");
            assertThat(s3ContentWriter.lastContent).isEqualTo("# 공부 노트\n\n내용");
            assertThat(content.getNotionPageId()).isEqualTo("page-1");
            assertThat(contentRepository.findById(content.getId())).isPresent();
        }

        @Test
        void 노션_업로드_키는_페이지_ID로_만들어진다() {
            // given
            notionApiClient.markdown = "# 내용";

            // when
            notionUploadService.uploadNotionPage("member-1", connection.getId(), "page-1");

            // then
            assertThat(s3ContentWriter.lastKey).isEqualTo("member/member-1/notion/page-1.md");
        }

        @Test
        void 다른_페이지는_다른_키에_올라간다() {
            // given
            pageRepository.replaceAllForConnection(connection.getId(), List.of(
                    NotionPage.of(connection.getId(), "page-1", "공부 노트"),
                    NotionPage.of(connection.getId(), "page-2", "다른 노트")));
            notionApiClient.markdown = "# 내용";

            // when
            notionUploadService.uploadNotionPage("member-1", connection.getId(), "page-1");
            String firstKey = s3ContentWriter.lastKey;
            notionUploadService.uploadNotionPage("member-1", connection.getId(), "page-2");

            // then
            assertThat(firstKey).isEqualTo("member/member-1/notion/page-1.md");
            assertThat(s3ContentWriter.lastKey).isEqualTo("member/member-1/notion/page-2.md");
        }

        @Test
        void 같은_노션_페이지를_다시_업로드하면_기존_file을_재사용하고_새_레코드를_만들지_않는다() {
            // given
            notionApiClient.markdown = "# v1";
            Content first = notionUploadService.uploadNotionPage("member-1", connection.getId(), "page-1").content();

            // when
            Content second = notionUploadService.uploadNotionPage("member-1", connection.getId(), "page-1").content();

            // then
            assertThat(second.getId()).isEqualTo(first.getId());
            assertThat(contentRepository.count()).isEqualTo(1);
        }

        @Test
        void 재업로드하면_같은_S3_키에_최신_마크다운을_덮어쓴다() {
            // given
            notionApiClient.markdown = "# v1";
            notionUploadService.uploadNotionPage("member-1", connection.getId(), "page-1");
            String firstKey = s3ContentWriter.lastKey;
            notionApiClient.markdown = "# v2 최신 내용";

            // when
            notionUploadService.uploadNotionPage("member-1", connection.getId(), "page-1");

            // then
            assertThat(s3ContentWriter.lastKey).isEqualTo(firstKey);
            assertThat(s3ContentWriter.lastKey).isEqualTo("member/member-1/notion/page-1.md");
            assertThat(s3ContentWriter.lastContent).isEqualTo("# v2 최신 내용");
        }

        @Test
        void 재업로드하면_fileSize가_최신_내용_기준으로_갱신된다() {
            // given
            notionApiClient.markdown = "# v1";
            notionUploadService.uploadNotionPage("member-1", connection.getId(), "page-1");
            notionApiClient.markdown = "# v2 훨씬 더 길어진 최신 내용";

            // when
            Content updated = notionUploadService.uploadNotionPage("member-1", connection.getId(), "page-1").content();

            // then
            assertThat(updated.getFileSize())
                    .isEqualTo("# v2 훨씬 더 길어진 최신 내용".getBytes(java.nio.charset.StandardCharsets.UTF_8).length);
        }

        @Test
        void 동시_중복_요청으로_유니크_제약에_걸리면_기존_file을_반환해_멱등하게_응답한다() {
            // given — 승자가 이미 저장했지만 패자의 첫 조회는 커밋 전이라 빈 결과를 보는 레이스
            notionApiClient.markdown = "# v1";
            Content winner = notionUploadService.uploadNotionPage("member-1", connection.getId(), "page-1").content();
            contentRepository.simulateRaceOnce = true;

            // when
            Content result = notionUploadService.uploadNotionPage("member-1", connection.getId(), "page-1").content();

            // then
            assertThat(result.getId()).isEqualTo(winner.getId());
            assertThat(contentRepository.count()).isEqualTo(1);
        }

        @Test
        void 재업로드해도_name과_createdAt은_최초_값을_유지한다() {
            // given
            notionApiClient.markdown = "# v1";
            Content first = notionUploadService.uploadNotionPage("member-1", connection.getId(), "page-1").content();
            pageRepository.replaceAllForConnection(connection.getId(), List.of(
                    NotionPage.of(connection.getId(), "page-1", "바뀐 제목")));

            // when
            Content second = notionUploadService.uploadNotionPage("member-1", connection.getId(), "page-1").content();

            // then
            assertThat(second.getName()).isEqualTo("공부 노트");
            assertThat(second.getCreatedAt()).isEqualTo(first.getCreatedAt());
        }

        @Test
        void 없는_커넥션이면_ConnectionNotFoundException을_던진다() {
            // when & then
            assertThatThrownBy(() -> notionUploadService.uploadNotionPage("member-1", "unknown", "page-1"))
                    .isInstanceOf(ConnectionNotFoundException.class);
        }

        @Test
        void 타인의_커넥션이면_ConnectionAccessDeniedException을_던진다() {
            // when & then
            assertThatThrownBy(() -> notionUploadService.uploadNotionPage("member-2", connection.getId(), "page-1"))
                    .isInstanceOf(ConnectionAccessDeniedException.class);
        }

        @Test
        void 노션이_401을_주면_ConnectionRevokedException을_던진다() {
            // given
            notionApiClient.error = new NotionUnauthorizedException();

            // when & then
            assertThatThrownBy(() -> notionUploadService.uploadNotionPage("member-1", connection.getId(), "page-1"))
                    .isInstanceOf(ConnectionRevokedException.class);
        }

        @Test
        void 캐시에_없는_페이지는_노션_단건_조회로_폴백해_업로드한다() {
            // given - sync가 끝나기 전이라 캐시에 없어도 노션에는 실재하는 페이지다
            notionApiClient.fallbackPage = new NotionPageNode("ghost", "온보딩 노트", null);
            notionApiClient.markdown = "# 내용";

            // when
            Content content = notionUploadService.uploadNotionPage("member-1", connection.getId(), "ghost").content();

            // then - 제목은 폴백 조회 결과를 쓴다
            assertThat(content.getName()).isEqualTo("온보딩 노트");
            assertThat(content.getNotionPageId()).isEqualTo("ghost");
        }

        @Test
        void 캐시에도_노션에도_없는_페이지면_NotionPageNotFoundException을_던진다() {
            // given
            notionApiClient.fallbackPage = null;

            // when & then
            assertThatThrownBy(() -> notionUploadService.uploadNotionPage("member-1", connection.getId(), "ghost"))
                    .isInstanceOf(NotionPageNotFoundException.class);
        }

        @Test
        void 폴백_조회에서_노션이_401을_주면_ConnectionRevokedException을_던진다() {
            // given
            notionApiClient.fetchPageError = new NotionUnauthorizedException();

            // when & then
            assertThatThrownBy(() -> notionUploadService.uploadNotionPage("member-1", connection.getId(), "ghost"))
                    .isInstanceOf(ConnectionRevokedException.class);
        }

        @Test
        void 빈_페이지면_EmptyNotionPageException을_던지고_S3에_올리지_않는다() {
            // given
            notionApiClient.markdown = "";

            // when & then
            assertThatThrownBy(() -> notionUploadService.uploadNotionPage("member-1", connection.getId(), "page-1"))
                    .isInstanceOf(EmptyNotionPageException.class);
            assertThat(s3ContentWriter.lastKey).isNull();
        }

        @Test
        void 공백만_있는_페이지도_EmptyNotionPageException을_던진다() {
            // given
            notionApiClient.markdown = "  \n\n  ";

            // when & then
            assertThatThrownBy(() -> notionUploadService.uploadNotionPage("member-1", connection.getId(), "page-1"))
                    .isInstanceOf(EmptyNotionPageException.class);
        }

        @Test
        void 자리표시자_태그만_남은_페이지도_EmptyNotionPageException을_던진다() {
            // given - 북마크·임베드만 있는 페이지는 <unknown/>·<empty-block/>만 남는다
            notionApiClient.markdown = "<unknown url=\"https://notion.com/abc#def\"/>\n<empty-block/>";

            // when & then - 자리표시자는 내용이 아니므로 학습할 것이 없다
            assertThatThrownBy(() -> notionUploadService.uploadNotionPage("member-1", connection.getId(), "page-1"))
                    .isInstanceOf(EmptyNotionPageException.class);
            assertThat(s3ContentWriter.lastKey).isNull();
        }

        @Test
        void 빈_페이지는_notion_import_failed_reason이_notion_page_empty다() {
            // given
            notionApiClient.markdown = "";

            // when & then — 사용자 쪽 페이지 상태라 unknown이 아닌 고유 사유로 집계한다
            assertThatThrownBy(() -> notionUploadService.uploadNotionPage("member-1", connection.getId(), "page-1"))
                    .isInstanceOf(EmptyNotionPageException.class);
            assertThat(analytics.lastReason).isEqualTo("notion_page_empty");
        }

        @Test
        void 마크다운_S3_저장_실패는_notion_import_failed_reason이_storage_failed다() {
            // given
            notionApiClient.markdown = "본문";
            s3ContentWriter.failTextUpload = true;

            // when & then — 우리 저장소 구간의 실패는 인프라 사유로 집계한다
            assertThatThrownBy(() -> notionUploadService.uploadNotionPage("member-1", connection.getId(), "page-1"))
                    .isInstanceOf(S3UploadException.class);
            assertThat(analytics.lastReason).isEqualTo("storage_failed");
        }

        @Test
        void 채워_넣지_못한_블록이_남으면_NotionPageIncompleteException을_던지고_S3에_올리지_않는다() {
            // given - 결손된 자료를 정상 문서로 저장하면 그 상태로 퀴즈가 만들어진다
            notionApiClient.markdown = "앞부분<unknown url=\"https://notion.com/abc#def\"/>";
            notionApiClient.unresolvedBlocks = List.of(
                    new NotionPageMarkdown.UnresolvedBlock("block-1", "https://notion.com/abc#def"));

            // when & then
            assertThatThrownBy(() -> notionUploadService.uploadNotionPage("member-1", connection.getId(), "page-1"))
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
            assertThatThrownBy(() -> notionUploadService.uploadNotionPage("member-1", connection.getId(), "page-1"))
                    .isInstanceOf(NotionPageIncompleteException.class);
            assertThat(analytics.events).contains("notion_import_failed");
            assertThat(analytics.lastReason).isEqualTo("notion_page_incomplete");
        }

        @Test
        void 빈_페이지로_재업로드하면_기존_S3_객체와_file_레코드가_보존된다() {
            // given
            notionApiClient.markdown = "# v1";
            Content first = notionUploadService.uploadNotionPage("member-1", connection.getId(), "page-1").content();
            long firstSize = first.getFileSize();
            notionApiClient.markdown = "";

            // when & then
            assertThatThrownBy(() -> notionUploadService.uploadNotionPage("member-1", connection.getId(), "page-1"))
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
            assertThatThrownBy(() -> notionUploadService.uploadNotionPage("member-1", connection.getId(), "page-1"))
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
            Content content = notionUploadService.uploadNotionPage("member-1", connection.getId(), "page-1").content();

            // then
            assertThat(content.getFileSize()).isEqualTo(SOURCE_SIZE_LIMIT);
        }

        @Test
        void 한도를_넘는_페이지로_재업로드하면_기존_S3_객체와_file_레코드가_보존된다() {
            // given
            notionApiClient.markdown = "# v1";
            Content first = notionUploadService.uploadNotionPage("member-1", connection.getId(), "page-1").content();
            long firstSize = first.getFileSize();
            notionApiClient.markdown = "a".repeat((int) SOURCE_SIZE_LIMIT + 1);

            // when & then
            assertThatThrownBy(() -> notionUploadService.uploadNotionPage("member-1", connection.getId(), "page-1"))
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
            assertThatThrownBy(() -> notionUploadService.uploadNotionPage("member-1", connection.getId(), "page-1"))
                    .isInstanceOf(NotionPageSizeLimitExceededException.class);
            assertThat(analytics.events).contains("notion_import_failed");
            assertThat(analytics.lastReason).isEqualTo("notion_page_size_exceeded");
        }
    }

    // DEV-645 — 토큰은 가져오기 때 재어 파일에 저장하고 크레딧으로 안내한다. 이미지 토큰을 세려면 notion_image 행이
    // 있어야 하므로 기록(record) 뒤에 잰다. 생성 요청은 이 값으로만 과금한다.
    @Nested
    class 노션_토큰_측정 {

        @Test
        void 가져오면_기록한_콘텐츠의_토큰을_재고_토큰_비례_크레딧을_돌려준다() {
            // given — 1만5천 토큰 → ⌈1.5⌉ = 2크레딧
            notionApiClient.markdown = "# 공부 노트\n\n내용";
            org.mockito.Mockito.when(tokenPolicy.measure(org.mockito.ArgumentMatchers.any())).thenReturn(15_000);

            // when
            UploadedContent uploaded = notionUploadService.uploadNotionPage("member-1", connection.getId(), "page-1");

            // then
            org.mockito.Mockito.verify(tokenPolicy).measure(org.mockito.ArgumentMatchers.argThat(
                    c -> c != null && c.getId().equals(uploaded.content().getId())
                            && contentRepository.findById(c.getId()).isPresent()));
            assertThat(uploaded.credits()).isEqualTo(2);
            assertThat(analytics.events).containsExactly("notion_import_completed");
        }

        @Test
        void 측정이_실패하면_가져오기를_실패시키고_실패_사유를_남긴다() {
            // given
            notionApiClient.markdown = "# 공부 노트\n\n내용";
            org.mockito.Mockito.when(tokenPolicy.measure(org.mockito.ArgumentMatchers.any())).thenThrow(
                    new TokenCountException(TokenCountException.FailureType.PROVIDER_FAILURE, "provider 실패"));

            // when & then
            assertThatThrownBy(() -> notionUploadService.uploadNotionPage("member-1", connection.getId(), "page-1"))
                    .isInstanceOf(TokenCountException.class);
            assertThat(analytics.events).containsExactly("notion_import_failed");
            assertThat(analytics.lastReason).isEqualTo("token_count_failed");
        }
    }

    @Nested
    class 노션_이미지_이관 {

        static final byte[] PNG_BYTES = {(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A, 1};
        static final byte[] JPEG_BYTES = {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0, 2};

        String notionUrl(String name) {
            return "https://prod-files-secure.s3.us-west-2.amazonaws.com/ws/block/" + name;
        }

        @Test
        void 이미지가_있는_페이지는_치환된_본문과_이미지_행이_함께_저장된다() {
            // given
            imageDownloader.serve(notionUrl("a.png"), PNG_BYTES);
            imageDownloader.serve(notionUrl("b.png"), PNG_BYTES);
            notionApiClient.markdown = "![](" + notionUrl("a.png") + ")\n![](" + notionUrl("b.png") + ")";

            // when
            Content content = notionUploadService.uploadNotionPage("member-1", connection.getId(), "page-1").content();

            // then — 본문에는 만료될 노션 URL이 남지 않는다
            assertThat(s3ContentWriter.lastContent).doesNotContain("prod-files-secure");
            assertThat(s3ContentWriter.lastContent).contains("member/member-1/notion-image/page-1/0.png");
            List<NotionImage> images = notionImageRepository.findAllByFileIdOrderByImageOrderAsc(content.getId());
            assertThat(images).hasSize(2);
            assertThat(images).extracting(NotionImage::getImageOrder).containsExactly(0, 1);
            assertThat(images).extracting(NotionImage::getObjectKey).containsExactly(
                    "member/member-1/notion-image/page-1/0.png", "member/member-1/notion-image/page-1/1.png");
            assertThat(images).allSatisfy(image -> assertThat(image.getFileId()).isEqualTo(content.getId()));
        }

        @Test
        void 같은_순번의_확장자가_바뀌면_이전_객체만_고아로_지운다() {
            // given — png→jpg: 개수는 같아도 키가 달라진다. 개수 비교로는 못 잡는 경우다
            imageDownloader.serve(notionUrl("pic"), PNG_BYTES);
            notionApiClient.markdown = "![](" + notionUrl("pic") + ")";
            notionUploadService.uploadNotionPage("member-1", connection.getId(), "page-1");
            imageDownloader.serve(notionUrl("pic"), JPEG_BYTES);

            // when
            Content content = notionUploadService.uploadNotionPage("member-1", connection.getId(), "page-1").content();

            // then
            assertThat(s3ContentWriter.deletedKeys).containsExactly("member/member-1/notion-image/page-1/0.png");
            List<NotionImage> images = notionImageRepository.findAllByFileIdOrderByImageOrderAsc(content.getId());
            assertThat(images).extracting(NotionImage::getObjectKey)
                    .containsExactly("member/member-1/notion-image/page-1/0.jpg");
        }

        @Test
        void 중간_이미지_삭제와_순서_변경은_차집합만_지운다() {
            // given — 3장 → (3번째, 1번째) 재배열: 키가 순번 기반이라 0·1번 키는 재사용되고 2번만 고아가 된다
            for (String name : List.of("a.png", "b.png", "c.png")) {
                imageDownloader.serve(notionUrl(name), PNG_BYTES);
            }
            notionApiClient.markdown = "![](" + notionUrl("a.png") + ")\n![](" + notionUrl("b.png") + ")\n![]("
                    + notionUrl("c.png") + ")";
            notionUploadService.uploadNotionPage("member-1", connection.getId(), "page-1");
            notionApiClient.markdown = "![](" + notionUrl("c.png") + ")\n![](" + notionUrl("a.png") + ")";

            // when
            Content content = notionUploadService.uploadNotionPage("member-1", connection.getId(), "page-1").content();

            // then
            assertThat(s3ContentWriter.deletedKeys).containsExactly("member/member-1/notion-image/page-1/2.png");
            assertThat(notionImageRepository.findAllByFileIdOrderByImageOrderAsc(content.getId())).hasSize(2);
        }

        @Test
        void 장수가_늘어나면_지울_고아가_없다() {
            // given
            imageDownloader.serve(notionUrl("a.png"), PNG_BYTES);
            imageDownloader.serve(notionUrl("b.png"), PNG_BYTES);
            notionApiClient.markdown = "![](" + notionUrl("a.png") + ")";
            notionUploadService.uploadNotionPage("member-1", connection.getId(), "page-1");
            notionApiClient.markdown = "![](" + notionUrl("a.png") + ")\n![](" + notionUrl("b.png") + ")";

            // when
            Content content = notionUploadService.uploadNotionPage("member-1", connection.getId(), "page-1").content();

            // then
            assertThat(s3ContentWriter.deletedKeys).isEmpty();
            assertThat(notionImageRepository.findAllByFileIdOrderByImageOrderAsc(content.getId())).hasSize(2);
        }

        @Test
        void 이미지는_올라갔지만_마크다운_업로드가_실패하면_DB에_아무것도_저장되지_않는다() {
            // given — S3 IO는 트랜잭션 밖: 객체는 남지만 키가 결정적이라 재시도가 덮어쓴다
            imageDownloader.serve(notionUrl("a.png"), PNG_BYTES);
            notionApiClient.markdown = "![](" + notionUrl("a.png") + ")";
            s3ContentWriter.failTextUpload = true;

            // when & then
            assertThatThrownBy(() -> notionUploadService.uploadNotionPage("member-1", connection.getId(), "page-1"))
                    .isInstanceOf(RuntimeException.class);
            assertThat(contentRepository.count()).isZero();
            assertThat(notionImageRepository.store).isEmpty();
        }

        @Test
        void 이미지_다운로드_실패는_download_failed_사유로_기록되고_저장되지_않는다() {
            // given — 등록하지 않은 URL은 다운로드가 실패한다
            notionApiClient.markdown = "![](" + notionUrl("missing.png") + ")";

            // when & then
            assertThatThrownBy(() -> notionUploadService.uploadNotionPage("member-1", connection.getId(), "page-1"))
                    .isInstanceOf(NotionImageRelocationException.class);
            assertThat(analytics.events).contains("notion_import_failed");
            assertThat(analytics.lastReason).isEqualTo("download_failed");
            assertThat(contentRepository.count()).isZero();
            assertThat(s3ContentWriter.lastKey).isNull();
        }

        @Test
        void 외부_호스트_이미지는_원본_URL을_유지한_채_저장된다() {
            // given — 만료되지 않는 남의 URL은 이관 대상이 아니다
            notionApiClient.markdown = "![외부](https://example.com/photo.png)";

            // when
            Content content = notionUploadService.uploadNotionPage("member-1", connection.getId(), "page-1").content();

            // then
            assertThat(s3ContentWriter.lastContent).contains("https://example.com/photo.png");
            assertThat(notionImageRepository.findAllByFileIdOrderByImageOrderAsc(content.getId())).isEmpty();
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

        // 컬럼 하나만 바꾸는 UPDATE 를 흉내 낸다 — 다른 필드는 그대로 둔다
        public void updateLlmInputTokens(String fileId, int llmInputTokens) {
            Content c = store.get(fileId);
            if (c != null) {
                store.put(fileId, Content.reconstitute(c.getId(), c.getMemberId(), c.getName(), c.getFileType(),
                        c.getFileSize(), c.getUrl(), c.getCreatedAt(), c.getNotionPageId(), llmInputTokens));
            }
        }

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

        @Override
        public List<Content> findAllByMemberIdAndFileType(String memberId, FileType fileType) {
            return store.values().stream()
                    .filter(c -> memberId.equals(c.getMemberId()) && fileType == c.getFileType())
                    .toList();
        }

        int count() {
            return store.size();
        }
    }

    static class FakeS3ContentWriter implements S3ContentWriter {

        String lastKey;
        String lastContent;
        String lastUrl;
        boolean failTextUpload;
        final Map<String, byte[]> binaryObjects = new ConcurrentHashMap<>();
        final List<String> deletedKeys = new CopyOnWriteArrayList<>();

        @Override
        public String upload(String key, String content, String contentType) {
            if (failTextUpload) {
                // 실제 PrivateS3ContentWriter와 같은 타입으로 던진다 — 사유 매핑이 타입으로 판정되므로
                throw new S3UploadException(key, new RuntimeException("마크다운 업로드 실패 주입"));
            }
            lastKey = key;
            lastContent = content;
            lastUrl = "https://test-bucket.s3.us-east-1.amazonaws.com/" + key;
            return lastUrl;
        }

        @Override
        public String upload(String key, byte[] content, String contentType) {
            binaryObjects.put(key, content);
            return "https://test-bucket.s3.us-east-1.amazonaws.com/" + key;
        }

        @Override
        public void delete(String key) {
            deletedKeys.add(key);
            binaryObjects.remove(key);
        }
    }

    static class FakeImageDownloader implements RemoteImageDownloader {

        final Map<String, DownloadedImage> responses = new ConcurrentHashMap<>();

        void serve(String url, byte[] bytes) {
            responses.put(url, new DownloadedImage(bytes, null, url));
        }

        @Override
        public DownloadedImage download(String url) {
            DownloadedImage image = responses.get(url);
            if (image == null) {
                throw new IllegalStateException("등록되지 않은 이미지 URL: " + url);
            }
            return image;
        }
    }

    // 규격 내 이미지를 그대로 통과시키는 동작 — 형식·바이트 무변경
    static class PassThroughFitter implements ImageFitter {
        @Override
        public FittedImage fit(byte[] source, ImageType type, ImageDeliveryLimits limits) {
            return new FittedImage(source, type, 100, 100, false);
        }
    }

    static class InMemoryNotionImageRepository implements NotionImageRepository {

        final Map<String, List<NotionImage>> store = new HashMap<>();

        @Override
        public List<NotionImage> findAllByFileIdOrderByImageOrderAsc(String fileId) {
            return store.getOrDefault(fileId, List.of()).stream()
                    .sorted(Comparator.comparingInt(NotionImage::getImageOrder))
                    .toList();
        }

        @Override
        public void saveAll(List<NotionImage> images) {
            for (NotionImage image : images) {
                store.computeIfAbsent(image.getFileId(), k -> new ArrayList<>()).add(image);
            }
        }

        @Override
        public void deleteByFileId(String fileId) {
            store.remove(fileId);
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

        List<NotionPage> findAllByConnectionId(String connectionId) {
            return store.getOrDefault(connectionId, List.of());
        }

        @Override
        public Page<NotionPage> findByConnectionId(String connectionId, int page, int size) {
            List<NotionPage> all = findAllByConnectionId(connectionId);
            return new PageImpl<>(all, PageRequest.of(page, size), all.size());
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

        @Override
        public Map<String, Long> countByConnectionIds(Collection<String> connectionIds) {
            Map<String, Long> counts = new HashMap<>();
            for (String id : connectionIds) {
                if (store.containsKey(id)) {
                    counts.put(id, (long) store.get(id).size());
                }
            }
            return counts;
        }
    }

    static class StubNotionApiClient implements NotionApiClient {

        String markdown = "본문";
        RuntimeException error;
        List<NotionPageMarkdown.UnresolvedBlock> unresolvedBlocks = List.of();
        NotionPageNode fallbackPage;
        RuntimeException fetchPageError;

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

        @Override
        public Optional<NotionPageNode> fetchPage(String accessToken, String notionPageId) {
            if (fetchPageError != null) {
                throw fetchPageError;
            }
            return Optional.ofNullable(fallbackPage);
        }
    }
}
