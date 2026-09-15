package kr.moondeuk.api.review.generation.infrastructure.ai.splitter.pdf;

import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PdfSliceParamsTest {

    private static final long DEFAULT_MAX_SLICE_BYTES = 4_718_592L;

    private static PdfSliceParams of(Long maxSliceBytes, Integer pagesPerSlice) {
        return PdfSliceParams.of(maxSliceBytes, pagesPerSlice, DEFAULT_MAX_SLICE_BYTES);
    }

    @Nested
    class 예산_모드 {

        @Test
        void 오버라이드가_없으면_기본_바이트_예산을_쓴다() {
            // when
            PdfSliceParams params = of(null, null);

            // then
            assertThat(params.maxSliceBytes()).isEqualTo(DEFAULT_MAX_SLICE_BYTES);
            assertThat(params.pagesPerSlice()).isNull();
        }

        @Test
        void 예산이_1이면_허용된다() {
            // when
            PdfSliceParams params = of(1L, null);

            // then
            assertThat(params.maxSliceBytes()).isEqualTo(1L);
        }

        @Test
        void 예산이_0이면_예외가_발생한다() {
            // when & then
            assertThatThrownBy(() -> of(0L, null))
                    .isInstanceOf(IllegalArgumentException.class);
        }

        @Test
        void 예산이_상한이면_허용된다() {
            // when
            PdfSliceParams params = of(4_718_592L, null);

            // then
            assertThat(params.maxSliceBytes()).isEqualTo(4_718_592L);
        }

        @Test
        void 예산이_상한을_넘으면_예외가_발생한다() {
            // when & then
            assertThatThrownBy(() -> of(4_718_593L, null))
                    .isInstanceOf(IllegalArgumentException.class);
        }
    }

    @Nested
    class 고정_페이지_모드 {

        @Test
        void 고정_페이지_수가_1이면_허용된다() {
            // when
            PdfSliceParams params = of(null, 1);

            // then
            assertThat(params.pagesPerSlice()).isEqualTo(1);
        }

        @Test
        void 고정_페이지_수가_0이면_예외가_발생한다() {
            // when & then
            assertThatThrownBy(() -> of(null, 0))
                    .isInstanceOf(IllegalArgumentException.class);
        }

        @Test
        void 고정_페이지_수가_상한이면_허용된다() {
            // when
            PdfSliceParams params = of(null, 1_000);

            // then
            assertThat(params.pagesPerSlice()).isEqualTo(1_000);
        }

        @Test
        void 고정_페이지_수가_상한을_넘으면_예외가_발생한다() {
            // when & then
            assertThatThrownBy(() -> of(null, 1_001))
                    .isInstanceOf(IllegalArgumentException.class);
        }

        @Test
        void 예산과_고정_페이지_수를_동시에_주면_예외가_발생한다() {
            // when & then — 모드 충돌
            assertThatThrownBy(() -> of(1_000_000L, 5))
                    .isInstanceOf(IllegalArgumentException.class);
        }

        @Test
        void fixedPages는_겹침이_창_크기_이상이면_거부한다() {
            assertThatThrownBy(() -> PdfSliceParams.fixedPages(5, 5)).isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() -> PdfSliceParams.fixedPages(5, -1)).isInstanceOf(IllegalArgumentException.class);
            assertThat(PdfSliceParams.fixedPages(5, 1).overlapPages()).isEqualTo(1);
            assertThat(PdfSliceParams.of(null, 3, 4_718_592L).overlapPages()).isZero();
            assertThat(PdfSliceParams.byteBudget(4_718_592L, 4).overlapPages()).isZero();
        }
    }
}
