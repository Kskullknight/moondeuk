package kr.moondeuk.api.content.infrastructure.office;

import kr.moondeuk.api.content.domain.FileType;
import kr.moondeuk.api.content.exception.OfficeDocumentParseException;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class OfficeTextExtractorTest {

    private final OfficeTextExtractor extractor = new OfficeTextExtractor();

    @Nested
    class docx {

        @Test
        void 문단_텍스트를_줄바꿈으로_이어_추출한다() {
            // given
            byte[] docx = docxWithParagraphs("첫 문단", "second paragraph");

            // when
            String text = extractor.extract(FileType.DOCX, docx);

            // then
            assertThat(text).isEqualTo("첫 문단\nsecond paragraph\n");
        }

        @Test
        void 문단이_없으면_빈_문자열이다() {
            // given
            byte[] docx = docxWithParagraphs();

            // when
            String text = extractor.extract(FileType.DOCX, docx);

            // then
            assertThat(text).isEmpty();
        }

        @Test
        void docx가_아닌_바이트는_OfficeDocumentParseException을_던진다() {
            // when & then
            assertThatThrownBy(() -> extractor.extract(FileType.DOCX, new byte[]{1, 2, 3}))
                    .isInstanceOf(OfficeDocumentParseException.class);
        }
    }

    @Nested
    class doc {

        @Test
        void 구형_바이너리_문서의_텍스트를_추출한다() {
            // given: textutil로 만든 Word 97 픽스처(src/test/resources/fixtures/sample.doc)
            byte[] doc = fixture("fixtures/sample.doc");

            // when
            String text = extractor.extract(FileType.DOC, doc);

            // then
            assertThat(text).contains("Word 97 fixture").contains("한글 문단입니다.");
        }

        @Test
        void doc가_아닌_바이트는_OfficeDocumentParseException을_던진다() {
            // when & then
            assertThatThrownBy(() -> extractor.extract(FileType.DOC, "plain text".getBytes()))
                    .isInstanceOf(OfficeDocumentParseException.class);
        }

        @Test
        void docx_바이트를_doc으로_읽으면_OfficeDocumentParseException을_던진다() {
            // given: 확장자와 실제 형식이 다른 파일
            byte[] docx = docxWithParagraphs("본문");

            // when & then
            assertThatThrownBy(() -> extractor.extract(FileType.DOC, docx))
                    .isInstanceOf(OfficeDocumentParseException.class);
        }
    }

    @Test
    void 오피스_형식이_아닌_FileType은_IllegalArgumentException이다() {
        // when & then
        assertThatThrownBy(() -> extractor.extract(FileType.PDF, new byte[0]))
                .isInstanceOf(IllegalArgumentException.class);
    }

    static byte[] docxWithParagraphs(String... paragraphs) {
        try (XWPFDocument document = new XWPFDocument()) {
            for (String paragraph : paragraphs) {
                document.createParagraph().createRun().setText(paragraph);
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            document.write(out);
            return out.toByteArray();
        } catch (IOException e) {
            throw new UncheckedIOException("테스트 docx 생성 실패", e);
        }
    }

    static byte[] fixture(String path) {
        try (InputStream in = OfficeTextExtractorTest.class.getClassLoader().getResourceAsStream(path)) {
            if (in == null) {
                throw new IllegalStateException("픽스처 없음: " + path);
            }
            return in.readAllBytes();
        } catch (IOException e) {
            throw new UncheckedIOException("픽스처 로드 실패: " + path, e);
        }
    }
}
