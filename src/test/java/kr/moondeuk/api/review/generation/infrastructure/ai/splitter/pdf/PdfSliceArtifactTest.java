package kr.moondeuk.api.review.generation.infrastructure.ai.splitter.pdf;

import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PdfSliceArtifactTest {

    private static PdfSliceArtifact artifact(String previewText, int pageStart, int pageEnd) {
        return new PdfSliceArtifact(previewText, pageStart, pageEnd, 100L, "member/m/chunkingfile/p/slice-1.pdf");
    }

    @Nested
    class 필드_검증 {

        @Test
        void 빈_텍스트는_허용된다() {
            // when — 스캔 PDF(텍스트 레이어 없음)는 빈 previewText로 관대하게 통과한다
            PdfSliceArtifact slice = artifact("", 1, 1);

            // then
            assertThat(slice.previewText()).isEmpty();
        }

        @Test
        void 텍스트가_null이면_예외가_발생한다() {
            // when & then
            assertThatThrownBy(() -> artifact(null, 1, 1))
                    .isInstanceOf(IllegalArgumentException.class);
        }

        @Test
        void 시작_페이지가_1_미만이면_예외가_발생한다() {
            // when & then
            assertThatThrownBy(() -> artifact("본문", 0, 1))
                    .isInstanceOf(IllegalArgumentException.class);
        }

        @Test
        void 끝_페이지가_시작_페이지보다_앞이면_예외가_발생한다() {
            // when & then
            assertThatThrownBy(() -> artifact("본문", 3, 2))
                    .isInstanceOf(IllegalArgumentException.class);
        }
    }
}
