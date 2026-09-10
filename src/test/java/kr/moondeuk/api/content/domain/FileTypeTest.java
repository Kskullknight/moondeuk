package kr.moondeuk.api.content.domain;

import kr.moondeuk.api.content.exception.UnsupportedFileTypeException;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class FileTypeTest {

    @Nested
    class 파일명_판정 {

        @Test
        void 기존_형식_md와_pdf는_그대로_판정한다() {
            // when & then
            assertThat(FileType.from("note.md")).isEqualTo(FileType.MD);
            assertThat(FileType.from("paper.pdf")).isEqualTo(FileType.PDF);
        }

        @Test
        void txt는_TXT다() {
            // when & then
            assertThat(FileType.from("memo.txt")).isEqualTo(FileType.TXT);
        }

        @Test
        void doc는_DOC다() {
            // when & then
            assertThat(FileType.from("report.doc")).isEqualTo(FileType.DOC);
        }

        @Test
        void docx는_DOCX다() {
            // when & then
            assertThat(FileType.from("report.docx")).isEqualTo(FileType.DOCX);
        }

        @Test
        void ppt와_pptx는_PPT_PPTX다() {
            // when & then
            assertThat(FileType.from("slides.ppt")).isEqualTo(FileType.PPT);
            assertThat(FileType.from("slides.pptx")).isEqualTo(FileType.PPTX);
        }

        @Test
        void 확장자는_대소문자를_가리지_않는다() {
            // when & then
            assertThat(FileType.from("REPORT.DOCX")).isEqualTo(FileType.DOCX);
            assertThat(FileType.from("Memo.Txt")).isEqualTo(FileType.TXT);
        }

        @Test
        void 마지막_확장자만_본다() {
            // given: 중간에 점이 있어도 끝 확장자로 판정한다
            String fileName = "2026.09.03 회의록.docx";

            // when & then
            assertThat(FileType.from(fileName)).isEqualTo(FileType.DOCX);
        }
    }

    @Nested
    class 미지원_파일명 {

        @Test
        void 지원하지_않는_확장자는_예외를_던진다() {
            // when & then
            assertThatThrownBy(() -> FileType.from("archive.zip"))
                    .isInstanceOf(UnsupportedFileTypeException.class)
                    .satisfies(e -> assertThat(((UnsupportedFileTypeException) e).getFileName())
                            .isEqualTo("archive.zip"));
        }

        @Test
        void 확장자가_없으면_예외를_던진다() {
            // when & then
            assertThatThrownBy(() -> FileType.from("README"))
                    .isInstanceOf(UnsupportedFileTypeException.class);
        }

        @Test
        void 점으로_끝나면_예외를_던진다() {
            // when & then
            assertThatThrownBy(() -> FileType.from("note."))
                    .isInstanceOf(UnsupportedFileTypeException.class);
        }

        @Test
        void null이면_예외를_던진다() {
            // when & then
            assertThatThrownBy(() -> FileType.from(null))
                    .isInstanceOf(UnsupportedFileTypeException.class);
        }
    }

    @Nested
    class 저장_형식 {

        @Test
        void ppt_계열은_PDF로_저장된다() {
            // when & then
            assertThat(FileType.PPT.storedAs()).isEqualTo(FileType.PDF);
            assertThat(FileType.PPTX.storedAs()).isEqualTo(FileType.PDF);
            assertThat(FileType.PPT.isSlideDeck()).isTrue();
            assertThat(FileType.PPTX.isSlideDeck()).isTrue();
        }

        @Test
        void 나머지_형식은_받은_그대로_저장된다() {
            // when & then
            for (FileType type : new FileType[]{FileType.MD, FileType.PDF, FileType.TXT, FileType.DOC, FileType.DOCX}) {
                assertThat(type.storedAs()).isEqualTo(type);
                assertThat(type.isSlideDeck()).isFalse();
            }
        }
    }

    @Test
    void extension은_소문자_확장자_문자열이다() {
        // when & then
        assertThat(FileType.TXT.extension()).isEqualTo("txt");
        assertThat(FileType.DOC.extension()).isEqualTo("doc");
        assertThat(FileType.DOCX.extension()).isEqualTo("docx");
    }
}
