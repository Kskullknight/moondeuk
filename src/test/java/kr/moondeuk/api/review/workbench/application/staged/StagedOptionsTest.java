package kr.moondeuk.api.review.workbench.application.staged;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import kr.moondeuk.api.review.workbench.application.sentence.SentenceChunkOptions;

// 단계 파이프라인 요청 옵션 — null 은 기본, 범위 위반은 IllegalArgumentException(400). PdfSliceParams.fixedPages 가 거부할
// 조합(창 1·겹침 1)은 실행을 만들기 전 요청 스레드에서 걸러야 한다.
class StagedOptionsTest {

    private static StagedOptions of(Integer pages, Integer overlap, Integer maxConcepts, Integer perConcept) {
        return StagedOptions.of(pages, overlap, null, null, null, null, null, maxConcepts, perConcept, null);
    }

    @Nested
    class 기본값 {

        @Test
        void 비운_값은_기본값이다() {
            // given & when
            StagedOptions options = StagedOptions.of(null, null, null, null, null, null, null, null, null, null);

            // then
            assertThat(options).isEqualTo(StagedOptions.defaults());
            assertThat(options.pagesPerWindow()).isEqualTo(5);
            assertThat(options.overlapPages()).isEqualTo(1);
            assertThat(options.maxConceptsPerChunk()).isEqualTo(3);
            assertThat(options.quizzesPerConcept()).isEqualTo(3);
            assertThat(StagedOptions.defaults().chunk())
                    .isEqualTo(SentenceChunkOptions.of(null, null, null, null, null));
        }
    }

    @Nested
    class 범위_검증 {

        @Test
        void 겹침은_0_또는_1_이고_창보다_작아야_한다() {
            // when & then
            assertThatThrownBy(() -> of(5, 2, null, null))
                    .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("overlapPages");
            assertThatThrownBy(() -> of(1, 1, null, null))
                    .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("overlapPages");
            assertThatCode(() -> of(5, 0, null, null)).doesNotThrowAnyException();
        }

        @Test
        void 유지_문항_수는_비우거나_1_이상이다() {
            // when & then — null 은 "전부 유지", 0 은 거부
            assertThat(of(5, 1, null, null).keepPerConcept()).isNull();
            assertThat(StagedOptions.of(null, null, null, null, null, null, null, null, 3, 2).keepPerConcept()).isEqualTo(2);
            assertThatThrownBy(() -> StagedOptions.of(null, null, null, null, null, null, null, null, 3, 0))
                    .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("keepPerConcept");
        }

        @Test
        void 창_개념_문항_하한은_1() {
            // when & then
            assertThatThrownBy(() -> of(0, 0, null, null))
                    .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("pagesPerWindow");
            assertThatThrownBy(() -> of(5, 1, 0, null))
                    .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("maxConceptsPerChunk");
            assertThatThrownBy(() -> of(5, 1, null, 0))
                    .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("quizzesPerConcept");
        }
    }

    @Nested
    class 모델 {

        @Test
        void 모델은_빈_값만_기본으로_바꾼다() {
            // given
            StagedModels models = new StagedModels(" m1 ", "", null, "m4");

            // when
            StagedModels resolved = models.resolve("T", "G");

            // then — 전사는 전사 기본, 나머지 셋은 생성 기본. 값은 strip
            assertThat(resolved).isEqualTo(new StagedModels("m1", "G", "G", "m4"));
        }
    }
}
