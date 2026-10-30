package kr.moondeuk.api.review.generation.application;

import kr.moondeuk.api.content.domain.Content;
import kr.moondeuk.api.content.domain.FileType;
import kr.moondeuk.api.content.repository.ContentRepository;
import kr.moondeuk.api.review.generation.application.dto.PdfSplitPreviewResult;
import kr.moondeuk.api.review.generation.exception.ContentAccessDeniedException;
import kr.moondeuk.api.review.generation.exception.ContentNotFoundException;
import kr.moondeuk.api.review.generation.exception.PdfParseException;
import kr.moondeuk.api.review.generation.infrastructure.S3.S3ContentReader;
import kr.moondeuk.api.review.generation.infrastructure.ai.splitter.pdf.PdfSliceStore;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.encryption.AccessPermission;
import org.apache.pdfbox.pdmodel.encryption.StandardProtectionPolicy;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class PdfSplitPreviewServiceTest {

    private static final String MEMBER = "member-1";
    private static final String FILE = "file-1";
    private static final String URL = "https://bucket.s3.amazonaws.com/member/member-1/upload/doc.pdf";

    private ContentRepository contentRepository;
    private S3ContentReader contentReader;
    private PdfSliceStore sliceStore;
    private PdfSplitPreviewService service;
    private Content content;

    @BeforeEach
    void setUp() {
        contentRepository = mock(ContentRepository.class);
        contentReader = mock(S3ContentReader.class);
        sliceStore = mock(PdfSliceStore.class);
        service = new PdfSplitPreviewService(contentRepository,
                new PdfSlicingService(contentReader, sliceStore, new FileFanoutLimiter(1), true, 1754, 1169, 0.7f), 4_718_592L);
        content = mock(Content.class);
        when(contentRepository.findById(FILE)).thenReturn(Optional.of(content));
        when(content.isOwnedBy(MEMBER)).thenReturn(true);
        when(content.getFileType()).thenReturn(FileType.PDF);
        when(content.getUrl()).thenReturn(URL);
        when(sliceStore.storeSlice(anyString(), anyString(), anyInt(), any()))
                .thenAnswer(inv -> "member/%s/chunkingfile/%s/slice-%d.pdf"
                        .formatted(inv.getArgument(0), inv.getArgument(1), (int) inv.getArgument(2)));
    }

    private void givenPdf(String... pageTexts) {
        when(contentReader.download(URL)).thenReturn(pdfBytes(pageTexts));
    }

    // PdfFixtures는 splitter.pdf 테스트 패키지 전용(package-private)이라 최소 생성만 여기서 반복한다
    private static byte[] pdfBytes(String... pageTexts) {
        try (PDDocument document = new PDDocument();
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            for (String text : pageTexts) {
                PDPage page = new PDPage();
                document.addPage(page);
                try (PDPageContentStream contentStream = new PDPageContentStream(document, page)) {
                    if (!text.isEmpty()) {
                        contentStream.beginText();
                        contentStream.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA), 12);
                        contentStream.newLineAtOffset(50, 700);
                        contentStream.showText(text);
                        contentStream.endText();
                    }
                }
            }
            document.save(out);
            return out.toByteArray();
        } catch (IOException e) {
            throw new UncheckedIOException("테스트 PDF 생성 실패", e);
        }
    }

    // 소유자 비밀번호만(사용자 비밀번호 "") — 비밀번호 없이 열리지만 isEncrypted()는 true. 인쇄·복사 제한도 켠다.
    private static byte[] ownerPasswordPdfBytes(String... pageTexts) {
        AccessPermission permission = new AccessPermission();
        permission.setCanPrint(false);
        permission.setCanExtractContent(false);
        return protect(pdfBytes(pageTexts), "", permission);
    }

    // 사용자 비밀번호 — 비밀번호 없이는 열리지 않는다(InvalidPasswordException).
    private static byte[] userPasswordPdfBytes(String... pageTexts) {
        return protect(pdfBytes(pageTexts), "user", new AccessPermission());
    }

    private static byte[] protect(byte[] plain, String userPassword, AccessPermission permission) {
        try (PDDocument document = Loader.loadPDF(plain);
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            document.protect(new StandardProtectionPolicy("owner", userPassword, permission));
            document.save(out);
            return out.toByteArray();
        } catch (IOException e) {
            throw new UncheckedIOException("테스트 암호화 PDF 생성 실패", e);
        }
    }

    @Nested
    class 접근_검증 {

        @Test
        void fileId가_공백이면_예외가_발생한다() {
            // when & then
            assertThatThrownBy(() -> service.preview(MEMBER, " ", null, null))
                    .isInstanceOf(IllegalArgumentException.class);
        }

        @Test
        void 콘텐츠가_없으면_예외가_발생한다() {
            // given
            when(contentRepository.findById("없는-파일")).thenReturn(Optional.empty());

            // when & then
            assertThatThrownBy(() -> service.preview(MEMBER, "없는-파일", null, null))
                    .isInstanceOf(ContentNotFoundException.class);
        }

        @Test
        void 소유자가_아니면_예외가_발생한다() {
            // given
            when(content.isOwnedBy(MEMBER)).thenReturn(false);

            // when & then
            assertThatThrownBy(() -> service.preview(MEMBER, FILE, null, null))
                    .isInstanceOf(ContentAccessDeniedException.class);
        }

        @Test
        void PDF가_아닌_파일이면_예외가_발생한다() {
            // given
            when(content.getFileType()).thenReturn(FileType.MD);

            // when & then
            assertThatThrownBy(() -> service.preview(MEMBER, FILE, null, null))
                    .isInstanceOf(IllegalArgumentException.class);
        }
    }

    @Nested
    class 로드_검증 {

        @Test
        void PDF가_아닌_바이트면_파싱_예외가_발생한다() {
            // given
            when(contentReader.download(URL)).thenReturn("이것은 PDF가 아니다".getBytes(StandardCharsets.UTF_8));

            // when & then
            assertThatThrownBy(() -> service.preview(MEMBER, FILE, null, null))
                    .isInstanceOf(PdfParseException.class);
        }

        @Test
        void 빈_비밀번호로_열리는_암호화_PDF는_허용한다() throws IOException {
            // given - 소유자 비밀번호만 걸린 문서는 뷰어·Bedrock 모두 정상 처리한다(2026-09-10 Converse 실측)
            when(contentReader.download(URL)).thenReturn(ownerPasswordPdfBytes("one", "two"));

            // when — 고정 페이지 모드(1페이지씩)
            PdfSplitPreviewResult result = service.preview(MEMBER, FILE, null, 1);

            // then — 텍스트가 추출되고(권한 제한 무관), 저장된 슬라이스는 암호화가 벗겨진 PDF다
            assertThat(result.slices()).hasSize(2);
            assertThat(result.slices().get(0).previewText()).contains("one");
            assertThat(result.slices().get(1).previewText()).contains("two");
            ArgumentCaptor<byte[]> stored = ArgumentCaptor.forClass(byte[].class);
            verify(sliceStore).storeSlice(anyString(), anyString(), org.mockito.ArgumentMatchers.eq(1), stored.capture());
            try (PDDocument slice = Loader.loadPDF(stored.getValue())) {
                assertThat(slice.isEncrypted()).isFalse();
                assertThat(slice.getNumberOfPages()).isEqualTo(1);
            }
        }

        @Test
        void 사용자_비밀번호_PDF는_파싱_예외로_거부한다() {
            // given - 비밀번호 없이 열리지 않는 문서는 Bedrock도 거부한다(password protected)
            when(contentReader.download(URL)).thenReturn(userPasswordPdfBytes("secret"));

            // when & then — 저장소는 건드리지 않는다
            assertThatThrownBy(() -> service.preview(MEMBER, FILE, null, null))
                    .isInstanceOf(PdfParseException.class)
                    .hasMessageContaining("비밀번호");
            verifyNoInteractions(sliceStore);
        }
    }

    @Nested
    class 분할_실행 {

        @Test
        void previewId를_발급하고_슬라이스와_manifest를_저장한다() {
            // given
            givenPdf("one", "two");

            // when — 고정 페이지 모드(1페이지씩)
            PdfSplitPreviewResult result = service.preview(MEMBER, FILE, null, 1);

            // then
            assertThat(result.previewId()).isNotBlank();
            assertThat(result.slices()).hasSize(2);
            assertThat(result.slices().get(0).s3Key())
                    .isEqualTo("member/%s/chunkingfile/%s/slice-1.pdf".formatted(MEMBER, result.previewId()));
            verify(sliceStore).storeManifest(MEMBER, result.previewId(), result.slices());
        }

        @Test
        void 예산_모드에서는_기본_예산으로_전체가_한_슬라이스가_된다() {
            // given
            givenPdf("one", "two");

            // when
            PdfSplitPreviewResult result = service.preview(MEMBER, FILE, null, null);

            // then — 기본 예산(4.5MB)은 작은 테스트 PDF보다 훨씬 크다
            assertThat(result.slices()).hasSize(1);
            assertThat(result.slices().get(0).pageEnd()).isEqualTo(2);
        }
    }
}
