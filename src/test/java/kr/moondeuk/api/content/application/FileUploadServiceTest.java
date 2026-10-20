package kr.moondeuk.api.content.application;

import kr.moondeuk.api.content.application.dto.PresignedUpload;
import kr.moondeuk.api.content.application.dto.UploadedContent;
import kr.moondeuk.api.content.domain.Content;
import kr.moondeuk.api.content.domain.FileType;
import kr.moondeuk.api.content.domain.UploadLimitPolicy;
import kr.moondeuk.api.content.exception.EmptyUploadedFileException;
import kr.moondeuk.api.content.exception.FileNotUploadedException;
import kr.moondeuk.api.content.exception.FileSizeLimitExceededException;
import kr.moondeuk.api.content.exception.SourceConversionException;
import kr.moondeuk.api.content.exception.UnsupportedFileTypeException;
import kr.moondeuk.api.content.infrastructure.office.OfficePdfRenderer;
import kr.moondeuk.api.content.repository.ContentRepository;
import kr.moondeuk.api.credit.application.CreditPricing;
import kr.moondeuk.api.review.generation.application.LlmInputTokenPolicy;
import kr.moondeuk.api.review.generation.exception.TokenCountException;
import kr.moondeuk.api.support.FakeS3ContentWriter;
import kr.moondeuk.api.support.FakeS3ObjectReader;
import kr.moondeuk.api.support.FakeS3UploadUrlIssuer;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class FileUploadServiceTest {

    static final long SOURCE_SIZE_LIMIT = 4_718_592L;

    InMemoryContentRepository contentRepository;
    FakeS3UploadUrlIssuer uploadUrlIssuer;
    FakeS3ObjectReader objectReader;
    FakeS3ContentWriter contentWriter;
    StubOfficePdfRenderer slideRenderer;
    SimpleMeterRegistry meterRegistry;
    LlmInputTokenPolicy tokenPolicy;
    FileUploadService fileUploadService;

    @BeforeEach
    void setUp() {
        contentRepository = new InMemoryContentRepository();
        uploadUrlIssuer = new FakeS3UploadUrlIssuer();
        // 이 테스트는 markUploaded로 등록한 키만 "올라온 객체"로 본다 — 전역 기본값(모든 키 존재)을 끈다
        uploadUrlIssuer.objectPresent = false;
        objectReader = new FakeS3ObjectReader();
        contentWriter = new FakeS3ContentWriter();
        slideRenderer = new StubOfficePdfRenderer();
        meterRegistry = new SimpleMeterRegistry();
        tokenPolicy = mock(LlmInputTokenPolicy.class);
        // 운영 기본값 — 1크레딧 = 1만 토큰
        fileUploadService = new FileUploadService(contentRepository, uploadUrlIssuer,
                new UploadLimitPolicy(SOURCE_SIZE_LIMIT), objectReader, contentWriter, slideRenderer, meterRegistry,
                tokenPolicy, new CreditPricing(10_000));
    }

    @Nested
    class 파일_업로드_프리사인드 {

        @Test
        void presign은_PUT_URL과_contentId를_발급하고_DB에_저장하지_않는다() {
            // when
            PresignedUpload result = fileUploadService.presignUpload("member-1", "note.md", "text/markdown", 1024L);

            // then
            assertThat(result.contentId()).isNotBlank();
            assertThat(result.uploadUrl()).isEqualTo(uploadUrlIssuer.lastPresignedUrl);
            assertThat(result.expiresInSeconds()).isEqualTo(300);
            assertThat(uploadUrlIssuer.lastKey)
                    .startsWith("member/member-1/file/")
                    .contains(result.contentId())
                    .endsWith("-note.md");
            assertThat(contentRepository.findById(result.contentId())).isEmpty();
        }

        @Test
        void 같은_이름을_두_번_presign하면_contentId가_달라_다른_키가_발급된다() {
            // when
            fileUploadService.presignUpload("member-1", "note.md", "text/markdown", 1024L);
            String firstKey = uploadUrlIssuer.lastKey;
            fileUploadService.presignUpload("member-1", "note.md", "text/markdown", 1024L);

            // then
            assertThat(uploadUrlIssuer.lastKey).isNotEqualTo(firstKey);
        }

        @Test
        void presign은_지원하지_않는_확장자면_UnsupportedFileTypeException을_던진다() {
            // when & then
            assertThatThrownBy(() -> fileUploadService.presignUpload("member-1", "archive.zip", "application/zip", 1024L))
                    .isInstanceOf(UnsupportedFileTypeException.class);
        }

        @Test
        void presign은_fileSize가_한도를_넘으면_FileSizeLimitExceededException을_던진다() {
            // when & then
            assertThatThrownBy(() ->
                    fileUploadService.presignUpload("member-1", "doc.pdf", "application/pdf", SOURCE_SIZE_LIMIT + 1))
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
            PresignedUpload result = fileUploadService.presignUpload("member-1", "doc.pdf", "application/pdf", SOURCE_SIZE_LIMIT);

            // then
            assertThat(result.contentId()).isNotBlank();
        }

        @Test
        void presign은_fileSize가_없으면_IllegalArgumentException을_던진다() {
            // when & then
            assertThatThrownBy(() ->
                    fileUploadService.presignUpload("member-1", "doc.pdf", "application/pdf", null))
                    .isInstanceOf(IllegalArgumentException.class);
        }

        @Test
        void presign은_fileSize가_0이면_IllegalArgumentException을_던진다() {
            // when & then
            assertThatThrownBy(() ->
                    fileUploadService.presignUpload("member-1", "doc.pdf", "application/pdf", 0L))
                    .isInstanceOf(IllegalArgumentException.class);
        }

        @Test
        void complete는_S3에_객체가_있으면_실제size로_file을_저장한다() {
            // given
            PresignedUpload issued = fileUploadService.presignUpload("member-1", "doc.pdf", "application/pdf", 1024L);
            uploadUrlIssuer.markUploaded(uploadUrlIssuer.lastKey, 4096L);

            // when
            Content content = fileUploadService.completeUpload("member-1", issued.contentId(), "doc.pdf").content();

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
            PresignedUpload issued = fileUploadService.presignUpload("member-1", "doc.pdf", "application/pdf", 1024L);
            String presignedKey = uploadUrlIssuer.lastKey;
            uploadUrlIssuer.markUploaded(presignedKey, 4096L);

            // when
            fileUploadService.completeUpload("member-1", issued.contentId(), "doc.pdf");

            // then
            assertThat(uploadUrlIssuer.lastVerifiedKey).isEqualTo(presignedKey);
        }

        @Test
        void complete는_S3에_객체가_없으면_FileNotUploadedException을_던진다() {
            // given
            PresignedUpload issued = fileUploadService.presignUpload("member-1", "doc.pdf", "application/pdf", 1024L);

            // when & then
            assertThatThrownBy(() ->
                    fileUploadService.completeUpload("member-1", issued.contentId(), "doc.pdf"))
                    .isInstanceOf(FileNotUploadedException.class);
        }

        @Test
        void complete는_업로드된_객체가_0바이트면_EmptyUploadedFileException을_던지고_file을_저장하지_않는다() {
            // given
            PresignedUpload issued = fileUploadService.presignUpload("member-1", "doc.pdf", "application/pdf", 1024L);
            uploadUrlIssuer.markUploaded(uploadUrlIssuer.lastKey, 0L);

            // when & then
            assertThatThrownBy(() ->
                    fileUploadService.completeUpload("member-1", issued.contentId(), "doc.pdf"))
                    .isInstanceOf(EmptyUploadedFileException.class);
            assertThat(contentRepository.findById(issued.contentId())).isEmpty();
            assertThat(uploadUrlIssuer.deletedKeys).contains(uploadUrlIssuer.lastKey);
        }

        @Test
        void presign은_fileSize를_서명_contentLength로_바인딩한다() {
            // when
            fileUploadService.presignUpload("member-1", "doc.pdf", "application/pdf", 2048L);

            // then
            assertThat(uploadUrlIssuer.lastContentLength).isEqualTo(2048L);
        }

        @Test
        void complete는_실제_크기가_한도를_넘으면_예외를_던지고_객체를_삭제하며_file을_저장하지_않는다() {
            // given: presign은 정상 크기로 통과했지만 실제로는 한도 초과 객체가 올라온 경우
            PresignedUpload issued = fileUploadService.presignUpload("member-1", "doc.pdf", "application/pdf", 1024L);
            String key = uploadUrlIssuer.lastKey;
            uploadUrlIssuer.markUploaded(key, SOURCE_SIZE_LIMIT + 1);

            // when & then
            assertThatThrownBy(() ->
                    fileUploadService.completeUpload("member-1", issued.contentId(), "doc.pdf"))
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
            PresignedUpload issued = fileUploadService.presignUpload("member-1", "doc.pdf", "application/pdf", 1024L);
            uploadUrlIssuer.markUploaded(uploadUrlIssuer.lastKey, SOURCE_SIZE_LIMIT);

            // when
            Content content = fileUploadService.completeUpload("member-1", issued.contentId(), "doc.pdf").content();

            // then
            assertThat(content.getFileSize()).isEqualTo(SOURCE_SIZE_LIMIT);
            assertThat(uploadUrlIssuer.deletedKeys).isEmpty();
        }

        @Test
        void complete는_객체_삭제가_실패해도_크기_초과_예외를_유지하고_file을_저장하지_않는다() {
            // given
            PresignedUpload issued = fileUploadService.presignUpload("member-1", "doc.pdf", "application/pdf", 1024L);
            uploadUrlIssuer.markUploaded(uploadUrlIssuer.lastKey, SOURCE_SIZE_LIMIT + 1);
            uploadUrlIssuer.deleteFailure = true;

            // when & then
            assertThatThrownBy(() ->
                    fileUploadService.completeUpload("member-1", issued.contentId(), "doc.pdf"))
                    .isInstanceOf(FileSizeLimitExceededException.class);
            assertThat(contentRepository.findById(issued.contentId())).isEmpty();
        }

        @Test
        void complete는_객체_삭제가_실패해도_빈_파일_예외를_유지하고_file을_저장하지_않는다() {
            // given
            PresignedUpload issued = fileUploadService.presignUpload("member-1", "doc.pdf", "application/pdf", 1024L);
            uploadUrlIssuer.markUploaded(uploadUrlIssuer.lastKey, 0L);
            uploadUrlIssuer.deleteFailure = true;

            // when & then
            assertThatThrownBy(() ->
                    fileUploadService.completeUpload("member-1", issued.contentId(), "doc.pdf"))
                    .isInstanceOf(EmptyUploadedFileException.class);
            assertThat(contentRepository.findById(issued.contentId())).isEmpty();
        }
    }

    // DEV-645 — 토큰은 업로드 때 재어 파일에 저장하고 응답에 크레딧으로 안내한다. 생성 요청은 이 값으로만 과금한다.
    @Nested
    class 업로드_토큰_측정 {

        private PresignedUpload presignedPdf() {
            PresignedUpload issued = fileUploadService.presignUpload("member-1", "doc.pdf", "application/pdf", 1024L);
            uploadUrlIssuer.markUploaded(uploadUrlIssuer.lastKey, 4096L);
            return issued;
        }

        @Test
        void complete는_저장한_파일의_토큰을_재고_토큰_비례_크레딧을_돌려준다() {
            // given — 2만5천 토큰 → ⌈2.5⌉ = 3크레딧
            PresignedUpload issued = presignedPdf();
            when(tokenPolicy.measure(any())).thenReturn(25_000);

            // when
            UploadedContent uploaded = fileUploadService.completeUpload("member-1", issued.contentId(), "doc.pdf");

            // then
            verify(tokenPolicy).measure(argThat(c -> c != null && c.getId().equals(issued.contentId())));
            assertThat(uploaded.credits()).isEqualTo(3);
        }

        @Test
        void 측정이_실패하면_업로드를_실패시킨다() {
            // given — provider 장애(fail-closed: 토큰 없는 파일은 생성 요청에서 과금할 수 없다)
            PresignedUpload issued = presignedPdf();
            when(tokenPolicy.measure(any())).thenThrow(
                    new TokenCountException(TokenCountException.FailureType.PROVIDER_FAILURE, "provider 실패"));

            // when & then
            assertThatThrownBy(() -> fileUploadService.completeUpload("member-1", issued.contentId(), "doc.pdf"))
                    .isInstanceOf(TokenCountException.class);
        }

        @Test
        void 크기_초과로_거부된_업로드는_측정하지_않는다() {
            // given
            PresignedUpload issued = fileUploadService.presignUpload("member-1", "doc.pdf", "application/pdf", 1024L);
            uploadUrlIssuer.markUploaded(uploadUrlIssuer.lastKey, SOURCE_SIZE_LIMIT + 1);

            // when & then
            assertThatThrownBy(() -> fileUploadService.completeUpload("member-1", issued.contentId(), "doc.pdf"))
                    .isInstanceOf(FileSizeLimitExceededException.class);
            verify(tokenPolicy, never()).measure(any());
        }

        @Test
        void 슬라이드는_렌더링한_PDF를_잰다() {
            // given
            PresignedUpload issued = fileUploadService.presignUpload("member-1", "강의.pptx",
                    "application/vnd.openxmlformats-officedocument.presentationml.presentation", 1024L);
            uploadUrlIssuer.markUploaded(uploadUrlIssuer.lastKey, 4L);
            objectReader.register(uploadUrlIssuer.lastKey, new byte[]{1, 2, 3, 4});
            slideRenderer.result = new OfficePdfRenderer.RenderedPdf(new byte[3000], 12);

            // when
            fileUploadService.completeUpload("member-1", issued.contentId(), "강의.pptx");

            // then
            verify(tokenPolicy).measure(argThat(c -> c != null
                    && c.getFileType() == FileType.PDF && c.getUrl().endsWith(".pdf")));
        }
    }

    @Nested
    class 슬라이드_업로드_완료 {

        private static final byte[] ORIGINAL = {1, 2, 3, 4};

        private PresignedUpload presignedPptx() {
            PresignedUpload issued = fileUploadService.presignUpload("member-1", "강의.pptx",
                    "application/vnd.openxmlformats-officedocument.presentationml.presentation", 1024L);
            uploadUrlIssuer.markUploaded(uploadUrlIssuer.lastKey, ORIGINAL.length);
            objectReader.register(uploadUrlIssuer.lastKey, ORIGINAL);
            return issued;
        }

        @Test
        void pptx는_렌더링_PDF를_저장하고_Content는_그_PDF를_가리킨다() {
            // given
            PresignedUpload issued = presignedPptx();
            slideRenderer.result = new OfficePdfRenderer.RenderedPdf(new byte[3000], 12);

            // when
            Content content = fileUploadService.completeUpload("member-1", issued.contentId(), "강의.pptx").content();

            // then: 원본 바이트를 렌더러에 넘겼고, PDF 키(.pdf)에 application/pdf로 올렸다
            assertThat(slideRenderer.lastFileType).isEqualTo(FileType.PPTX);
            assertThat(slideRenderer.lastBytes).isEqualTo(ORIGINAL);
            String pdfKey = uploadUrlIssuer.lastKey.replaceAll("\\.pptx$", ".pdf");
            assertThat(contentWriter.binaryObjects).containsKey(pdfKey);
            assertThat(contentWriter.lastBinaryContentType).isEqualTo("application/pdf");
            assertThat(content.getId()).isEqualTo(issued.contentId());
            assertThat(content.getName()).isEqualTo("강의.pptx");
            assertThat(content.getFileType()).isEqualTo(FileType.PDF);
            assertThat(content.getFileSize()).isEqualTo(3000L);
            assertThat(content.getUrl()).endsWith(pdfKey);
            assertThat(contentRepository.findById(content.getId())).isPresent();
            // 원본 객체는 보관한다
            assertThat(uploadUrlIssuer.deletedKeys).isEmpty();
            assertThat(contentWriter.deletedKeys).isEmpty();
        }

        @Test
        void 변환_성공_시_소요시간을_타이머로_기록한다() {
            // given — 비동기 전환 여부를 실측으로 정하기 위한 계측(결정 6)
            PresignedUpload issued = presignedPptx();
            slideRenderer.result = new OfficePdfRenderer.RenderedPdf(new byte[10], 3);

            // when
            fileUploadService.completeUpload("member-1", issued.contentId(), "강의.pptx");

            // then
            assertThat(meterRegistry.find("content.slide_render").tag("fileType", "PPTX").tag("outcome", "success")
                    .timer()).isNotNull();
            assertThat(meterRegistry.find("content.slide_render").tag("outcome", "success").timer().count()).isEqualTo(1);
        }

        @Test
        void 변환_실패도_타이머에_outcome으로_남긴다() {
            // given
            PresignedUpload issued = presignedPptx();
            slideRenderer.failure = new SourceConversionException(FileType.PPTX, "렌더링 실패", null);

            // when & then
            assertThatThrownBy(() -> fileUploadService.completeUpload("member-1", issued.contentId(), "강의.pptx"))
                    .isInstanceOf(SourceConversionException.class);
            assertThat(meterRegistry.find("content.slide_render").tag("outcome", "conversion_failed").timer()).isNotNull();
        }

        @Test
        void ppt도_같은_경로로_PDF가_된다() {
            // given
            PresignedUpload issued = fileUploadService.presignUpload("member-1", "old.ppt", "application/vnd.ms-powerpoint", 1024L);
            uploadUrlIssuer.markUploaded(uploadUrlIssuer.lastKey, ORIGINAL.length);
            objectReader.register(uploadUrlIssuer.lastKey, ORIGINAL);
            slideRenderer.result = new OfficePdfRenderer.RenderedPdf(new byte[10], 1);

            // when
            Content content = fileUploadService.completeUpload("member-1", issued.contentId(), "old.ppt").content();

            // then
            assertThat(slideRenderer.lastFileType).isEqualTo(FileType.PPT);
            assertThat(content.getFileType()).isEqualTo(FileType.PDF);
        }

        @Test
        void 렌더링_PDF가_한도와_같으면_저장한다() {
            // given
            PresignedUpload issued = presignedPptx();
            slideRenderer.result = new OfficePdfRenderer.RenderedPdf(new byte[(int) SOURCE_SIZE_LIMIT], 40);

            // when
            Content content = fileUploadService.completeUpload("member-1", issued.contentId(), "강의.pptx").content();

            // then
            assertThat(content.getFileSize()).isEqualTo(SOURCE_SIZE_LIMIT);
        }

        @Test
        void 렌더링_PDF가_한도를_넘으면_PDF_크기로_거부하고_아무것도_저장하지_않는다() {
            // given
            PresignedUpload issued = presignedPptx();
            slideRenderer.result = new OfficePdfRenderer.RenderedPdf(new byte[(int) SOURCE_SIZE_LIMIT + 1], 41);

            // when & then
            assertThatThrownBy(() -> fileUploadService.completeUpload("member-1", issued.contentId(), "강의.pptx"))
                    .isInstanceOf(FileSizeLimitExceededException.class)
                    .satisfies(e -> {
                        FileSizeLimitExceededException ex = (FileSizeLimitExceededException) e;
                        assertThat(ex.actualBytes()).isEqualTo(SOURCE_SIZE_LIMIT + 1);
                        assertThat(ex.limitBytes()).isEqualTo(SOURCE_SIZE_LIMIT);
                    });
            assertThat(contentWriter.binaryObjects).isEmpty();
            assertThat(contentRepository.findById(issued.contentId())).isEmpty();
            // 원본은 그대로 둔다(변환 실패와 같은 원칙)
            assertThat(uploadUrlIssuer.deletedKeys).isEmpty();
        }

        @Test
        void 렌더링에_실패하면_파일명을_붙여_SourceConversionException을_던지고_아무것도_저장하지_않는다() {
            // given
            PresignedUpload issued = presignedPptx();
            slideRenderer.failure = new SourceConversionException(FileType.PPTX, "렌더링 실패", new RuntimeException("corrupt"));

            // when & then
            assertThatThrownBy(() -> fileUploadService.completeUpload("member-1", issued.contentId(), "강의.pptx"))
                    .isInstanceOf(SourceConversionException.class)
                    .satisfies(e -> assertThat(((SourceConversionException) e).fileName()).isEqualTo("강의.pptx"));
            assertThat(contentWriter.binaryObjects).isEmpty();
            assertThat(contentRepository.findById(issued.contentId())).isEmpty();
            assertThat(uploadUrlIssuer.deletedKeys).isEmpty();
        }

        @Test
        void 원본_검증은_변환보다_먼저다_원본이_한도를_넘으면_렌더러를_호출하지_않는다() {
            // given
            PresignedUpload issued = fileUploadService.presignUpload("member-1", "강의.pptx", "application/octet-stream", 1024L);
            uploadUrlIssuer.markUploaded(uploadUrlIssuer.lastKey, SOURCE_SIZE_LIMIT + 1);

            // when & then
            assertThatThrownBy(() -> fileUploadService.completeUpload("member-1", issued.contentId(), "강의.pptx"))
                    .isInstanceOf(FileSizeLimitExceededException.class);
            assertThat(slideRenderer.lastBytes).isNull();
        }

        @Test
        void 슬라이드가_아닌_파일은_렌더러와_S3_읽기를_건드리지_않는다() {
            // given
            PresignedUpload issued = fileUploadService.presignUpload("member-1", "doc.pdf", "application/pdf", 1024L);
            uploadUrlIssuer.markUploaded(uploadUrlIssuer.lastKey, 4096L);

            // when
            Content content = fileUploadService.completeUpload("member-1", issued.contentId(), "doc.pdf").content();

            // then
            assertThat(content.getFileType()).isEqualTo(FileType.PDF);
            assertThat(slideRenderer.lastBytes).isNull();
            assertThat(objectReader.lastKey).isNull();
            assertThat(contentWriter.binaryObjects).isEmpty();
        }
    }

    // 렌더링은 OfficePdfRendererTest가 검증한다 — 여기서는 결과·실패만 주입한다
    static class StubOfficePdfRenderer extends OfficePdfRenderer {
        FileType lastFileType;
        byte[] lastBytes;
        RenderedPdf result = new RenderedPdf(new byte[1], 1);
        RuntimeException failure;

        StubOfficePdfRenderer() {
            super("soffice", 180);
        }

        @Override
        public RenderedPdf render(FileType fileType, byte[] bytes) {
            lastFileType = fileType;
            lastBytes = bytes;
            if (failure != null) throw failure;
            return result;
        }
    }

    // 파일 업로드 경로는 id 조회·저장만 쓴다 — 노션 전용 메서드는 빈 결과를 돌려준다.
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

        @Override
        public Content save(Content content) {
            store.put(content.getId(), content);
            return content;
        }

        @Override
        public Optional<Content> findById(String id) {
            return Optional.ofNullable(store.get(id));
        }

        @Override
        public Optional<Content> findByMemberIdAndNotionPageId(String memberId, String notionPageId) {
            return Optional.empty();
        }

        @Override
        public List<Content> findAllByMemberIdAndFileType(String memberId, FileType fileType) {
            return List.of();
        }
    }
}
