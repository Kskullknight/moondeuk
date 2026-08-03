package kr.moondeuk.api.content.infrastructure.notion;

import kr.moondeuk.api.content.domain.ImageDeliveryLimits;
import kr.moondeuk.api.content.domain.ImageType;
import kr.moondeuk.api.content.exception.NotionImageRelocationException;
import kr.moondeuk.api.content.infrastructure.S3.S3ContentWriter;
import kr.moondeuk.api.content.infrastructure.image.FittedImage;
import kr.moondeuk.api.content.infrastructure.image.ImageFitter;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class NotionImageRelocatorTest {

    static final ImageDeliveryLimits LIMITS = new ImageDeliveryLimits(8000, 3_932_160L, 20);
    static final byte[] PNG_BYTES = {(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A, 1, 2, 3};
    static final byte[] JPEG_BYTES = {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0, 9, 9};
    static final String NOTION_URL_1 =
            "https://prod-files-secure.s3.us-west-2.amazonaws.com/ws/block/first.png?X-Amz-Expires=3600";
    static final String NOTION_URL_2 =
            "https://prod-files-secure.s3.us-west-2.amazonaws.com/ws/block/second.png?X-Amz-Expires=3600";

    StubDownloader downloader;
    PassThroughFitter fitter;
    RecordingWriter writer;
    NotionImageRelocator relocator;

    @BeforeEach
    void setUp() {
        downloader = new StubDownloader();
        fitter = new PassThroughFitter();
        writer = new RecordingWriter();
        relocator = new NotionImageRelocator(downloader, fitter, writer, LIMITS);
    }

    @Nested
    class 이관과_치환 {

        @Test
        void 노션_호스팅_이미지를_옮기고_본문_URL을_우리_S3_URL로_치환한다() {
            // given
            downloader.serve(NOTION_URL_1, PNG_BYTES, "image/png");
            String markdown = "# 제목\n\n![도표](" + NOTION_URL_1 + ")\n\n본문";

            // when
            NotionImageRelocator.RelocatedMarkdown result = relocator.relocate("member-1", "page-1", markdown);

            // then
            assertThat(result.images()).hasSize(1);
            NotionImageRelocator.RelocatedImage image = result.images().get(0);
            assertThat(image.order()).isZero();
            assertThat(image.objectKey()).isEqualTo("member/member-1/notion-image/page-1/0.png");
            assertThat(image.type()).isEqualTo(ImageType.PNG);
            assertThat(image.size()).isEqualTo(PNG_BYTES.length);
            assertThat(result.markdown()).isEqualTo("# 제목\n\n![도표](" + image.url() + ")\n\n본문");
            assertThat(writer.uploadedKeys).containsExactly("member/member-1/notion-image/page-1/0.png");
        }

        @Test
        void 이미지가_없는_본문은_그대로_반환한다() {
            // given
            String markdown = "# 이미지 없는 문서";

            // when
            NotionImageRelocator.RelocatedMarkdown result = relocator.relocate("member-1", "page-1", markdown);

            // then
            assertThat(result.markdown()).isEqualTo(markdown);
            assertThat(result.images()).isEmpty();
            assertThat(writer.uploadedKeys).isEmpty();
        }

        @Test
        void 노션이_아닌_호스트의_이미지는_이관하지_않고_원본을_유지한다() {
            // given — 사용자가 붙인 외부 링크는 만료되지 않는 남의 URL이다
            String markdown = "![외부](https://example.com/photo.png)";

            // when
            NotionImageRelocator.RelocatedMarkdown result = relocator.relocate("member-1", "page-1", markdown);

            // then
            assertThat(result.markdown()).isEqualTo(markdown);
            assertThat(result.images()).isEmpty();
        }

        @Test
        void 공식_path_style_URL도_노션_호스팅으로_판정해_이관한다() {
            // given
            String pathStyle = "https://s3.us-west-2.amazonaws.com/secure.notion-static.com/uuid/img.png";
            downloader.serve(pathStyle, PNG_BYTES, "image/png");
            String markdown = "![](" + pathStyle + ")";

            // when
            NotionImageRelocator.RelocatedMarkdown result = relocator.relocate("member-1", "page-1", markdown);

            // then
            assertThat(result.images()).hasSize(1);
            assertThat(result.markdown()).doesNotContain("secure.notion-static.com");
        }

        @Test
        void 키는_결정적이라_재이관해도_같은_키에_덮어쓴다() {
            // given
            downloader.serve(NOTION_URL_1, PNG_BYTES, "image/png");
            String markdown = "![](" + NOTION_URL_1 + ")";

            // when
            NotionImageRelocator.RelocatedMarkdown first = relocator.relocate("member-1", "page-1", markdown);
            NotionImageRelocator.RelocatedMarkdown second = relocator.relocate("member-1", "page-1", markdown);

            // then
            assertThat(first.images().get(0).objectKey()).isEqualTo(second.images().get(0).objectKey());
        }

        @Test
        void 여러_장을_병렬로_처리해도_본문_등장_순서가_순번이_된다() {
            // given — 앞 순번을 일부러 늦게 응답시켜 완료 순서와 등장 순서를 어긋나게 한다
            StringBuilder markdown = new StringBuilder();
            for (int i = 0; i < 6; i++) {
                String url = "https://prod-files-secure.s3.us-west-2.amazonaws.com/ws/block/img" + i + ".png";
                downloader.serve(url, PNG_BYTES, "image/png");
                downloader.delayMillis.put(url, (5 - i) * 30L);
                markdown.append("![그림").append(i).append("](").append(url).append(")\n");
            }

            // when
            NotionImageRelocator.RelocatedMarkdown result =
                    relocator.relocate("member-1", "page-1", markdown.toString());

            // then
            assertThat(result.images()).extracting(NotionImageRelocator.RelocatedImage::order)
                    .containsExactly(0, 1, 2, 3, 4, 5);
            for (int i = 0; i < 6; i++) {
                assertThat(result.images().get(i).objectKey())
                        .isEqualTo("member/member-1/notion-image/page-1/" + i + ".png");
                assertThat(result.markdown()).contains("![그림" + i + "](" + result.images().get(i).url() + ")");
            }
        }
    }

    @Nested
    class 형식_판정 {

        @Test
        void 확장자가_png라도_실제_바이트가_JPEG면_JPEG로_판정한다() {
            // given — magic bytes 우선. 확장자와 실제 형식이 다른 이미지가 실제로 있다
            downloader.serve(NOTION_URL_1, JPEG_BYTES, "image/png");
            String markdown = "![](" + NOTION_URL_1 + ")";

            // when
            NotionImageRelocator.RelocatedMarkdown result = relocator.relocate("member-1", "page-1", markdown);

            // then
            assertThat(result.images().get(0).type()).isEqualTo(ImageType.JPEG);
            assertThat(result.images().get(0).objectKey()).endsWith("/0.jpg");
        }

        @Test
        void 확장자가_없는_URL도_바이트로_형식을_판정한다() {
            // given
            String noExtension = "https://file.notion.so/f/attachment-token";
            downloader.serve(noExtension, PNG_BYTES, null);
            String markdown = "![](" + noExtension + ")";

            // when
            NotionImageRelocator.RelocatedMarkdown result = relocator.relocate("member-1", "page-1", markdown);

            // then
            assertThat(result.images().get(0).type()).isEqualTo(ImageType.PNG);
            assertThat(result.images().get(0).objectKey()).endsWith("/0.png");
        }
    }

    @Nested
    class 실패_처리 {

        @Test
        void 다운로드에_실패하면_해당_순번과_함께_업로드_전체를_실패시킨다() {
            // given — 원본 서명 URL을 남기고 성공하면 1시간 뒤 깨질 문서를 정상으로 저장하게 된다
            downloader.serve(NOTION_URL_1, PNG_BYTES, "image/png");
            String markdown = "![](" + NOTION_URL_1 + ")\n![](" + NOTION_URL_2 + ")";

            // when & then — 2번째(순번 1)는 등록되지 않아 다운로드가 실패한다
            assertThatThrownBy(() -> relocator.relocate("member-1", "page-1", markdown))
                    .isInstanceOf(NotionImageRelocationException.class)
                    .satisfies(e -> {
                        NotionImageRelocationException ex = (NotionImageRelocationException) e;
                        assertThat(ex.getReason()).isEqualTo("download_failed");
                        assertThat(ex.getImageOrder()).isEqualTo(1);
                    });
        }

        @Test
        void 리다이렉트가_노션_밖으로_이탈하면_거부한다() {
            // given — SSRF 방지: 최종 호스트를 다시 검증한다
            downloader.serve(NOTION_URL_1, PNG_BYTES, "image/png");
            downloader.finalUrlOverride.put(NOTION_URL_1, "https://evil.example.com/steal.png");

            // when & then
            assertThatThrownBy(() -> relocator.relocate("member-1", "page-1", "![](" + NOTION_URL_1 + ")"))
                    .isInstanceOf(NotionImageRelocationException.class)
                    .satisfies(e -> assertThat(((NotionImageRelocationException) e).getReason())
                            .isEqualTo("download_failed"));
        }

        @Test
        void S3_업로드에_실패하면_upload_failed로_실패시킨다() {
            // given
            downloader.serve(NOTION_URL_1, PNG_BYTES, "image/png");
            writer.failUploads = true;

            // when & then
            assertThatThrownBy(() -> relocator.relocate("member-1", "page-1", "![](" + NOTION_URL_1 + ")"))
                    .isInstanceOf(NotionImageRelocationException.class)
                    .satisfies(e -> {
                        NotionImageRelocationException ex = (NotionImageRelocationException) e;
                        assertThat(ex.getReason()).isEqualTo("upload_failed");
                        assertThat(ex.getImageOrder()).isZero();
                    });
        }

        @Test
        void 전체_예산을_초과하면_timeout으로_실패시킨다() {
            // given — 예산을 100ms로 줄이고 다운로드를 그보다 오래 지연시킨다
            NotionImageRelocator shortBudget =
                    new NotionImageRelocator(downloader, fitter, writer, LIMITS, Duration.ofMillis(100));
            downloader.serve(NOTION_URL_1, PNG_BYTES, "image/png");
            downloader.delayMillis.put(NOTION_URL_1, 5_000L);

            // when & then
            assertThatThrownBy(() -> shortBudget.relocate("member-1", "page-1", "![](" + NOTION_URL_1 + ")"))
                    .isInstanceOf(NotionImageRelocationException.class)
                    .satisfies(e -> assertThat(((NotionImageRelocationException) e).getReason())
                            .isEqualTo("timeout"));
        }
    }

    @Nested
    class 링크_파싱 {

        @Test
        void 이스케이프된_캡션과_뒤따르는_속성이_있어도_URL만_치환한다() {
            // given — Enhanced Markdown 표본에는 캡션 이스케이프(\{, \$)와 {color=...} 속성이 실제로 있다
            downloader.serve(NOTION_URL_1, PNG_BYTES, "image/png");
            String markdown = "![캡\\]션 \\{수식\\$](" + NOTION_URL_1 + "){color=\"blue\"}";

            // when
            NotionImageRelocator.RelocatedMarkdown result = relocator.relocate("member-1", "page-1", markdown);

            // then
            assertThat(result.markdown())
                    .isEqualTo("![캡\\]션 \\{수식\\$](" + result.images().get(0).url() + "){color=\"blue\"}");
        }

        @Test
        void URL에_괄호가_있어도_균형을_세어_끝까지_읽는다() {
            // given
            String urlWithParens = "https://prod-files-secure.s3.us-west-2.amazonaws.com/ws/block/img_(1).png";
            downloader.serve(urlWithParens, PNG_BYTES, "image/png");
            String markdown = "![](" + urlWithParens + ") 이후 본문";

            // when
            NotionImageRelocator.RelocatedMarkdown result = relocator.relocate("member-1", "page-1", markdown);

            // then
            assertThat(result.images()).hasSize(1);
            assertThat(result.markdown()).isEqualTo("![](" + result.images().get(0).url() + ") 이후 본문");
        }

        @Test
        void 이미지가_아닌_일반_링크는_건드리지_않는다() {
            // given
            String markdown = "[문서](" + NOTION_URL_1 + ")";

            // when
            NotionImageRelocator.RelocatedMarkdown result = relocator.relocate("member-1", "page-1", markdown);

            // then
            assertThat(result.markdown()).isEqualTo(markdown);
            assertThat(result.images()).isEmpty();
        }
    }

    // ── 페이크 ─────────────────────────────────────────────────────────────

    static class StubDownloader implements RemoteImageDownloader {
        final Map<String, DownloadedImage> responses = new ConcurrentHashMap<>();
        final Map<String, String> finalUrlOverride = new ConcurrentHashMap<>();
        final Map<String, Long> delayMillis = new ConcurrentHashMap<>();

        void serve(String url, byte[] bytes, String contentType) {
            responses.put(url, new DownloadedImage(bytes, contentType, url));
        }

        @Override
        public DownloadedImage download(String url) {
            Long delay = delayMillis.get(url);
            if (delay != null) {
                try {
                    Thread.sleep(delay);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException(e);
                }
            }
            DownloadedImage image = responses.get(url);
            if (image == null) {
                throw new IllegalStateException("등록되지 않은 URL: " + url);
            }
            String finalUrl = finalUrlOverride.getOrDefault(url, image.finalUrl());
            return new DownloadedImage(image.bytes(), image.contentType(), finalUrl);
        }
    }

    // 규격 내 이미지를 그대로 통과시키는 실제 동작을 흉내 낸다 — 바이트·형식 무변경
    static class PassThroughFitter implements ImageFitter {
        @Override
        public FittedImage fit(byte[] source, ImageType type, ImageDeliveryLimits limits) {
            return new FittedImage(source, type, 100, 100, false);
        }
    }

    static class RecordingWriter implements S3ContentWriter {
        final List<String> uploadedKeys = new CopyOnWriteArrayList<>();
        volatile boolean failUploads;

        @Override
        public String upload(String key, String content, String contentType) {
            return "https://test-bucket.s3.us-east-1.amazonaws.com/" + key;
        }

        @Override
        public String upload(String key, byte[] content, String contentType) {
            if (failUploads) {
                throw new IllegalStateException("업로드 실패 주입");
            }
            uploadedKeys.add(key);
            return "https://test-bucket.s3.us-east-1.amazonaws.com/" + key;
        }

        @Override
        public void delete(String key) {
        }
    }
}
