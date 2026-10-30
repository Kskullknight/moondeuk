package kr.moondeuk.api.review.generation.application.staged;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

// 단계 파이프라인 파일 진행률(DEV-655) — 전사 형식은 준비 5·전사 5–45·청킹 50·청크 스텝 50–100,
// 원문 형식(md·txt·노션)도 같은 구간 — 원문을 받으면 읽기 단계 끝(45)으로 친다. 값이 오를 때만 리스너에 알린다.
class StagedProgressTest {

    private List<Integer> reported;
    private StagedProgress progress;

    @BeforeEach
    void setUp() {
        reported = new ArrayList<>();
        progress = new StagedProgress(reported::add);
    }

    @Nested
    class 전사_형식 {

        @Test
        void 창을_자르면_5_창_전사마다_40을_창_수로_나눠_올리고_청킹에서_50이_된다() {
            // given
            progress.windowsSliced(4);

            // when
            for (int i = 0; i < 4; i++) {
                progress.windowTranscribed();
            }
            progress.chunked(6);

            // then
            assertThat(reported).containsExactly(5, 15, 25, 35, 45, 50);
        }

        @Test
        void 청크_스텝은_50에서_100까지_전체_스텝_수_3C_비율로_오른다() {
            // given
            progress.windowsSliced(1);
            progress.windowTranscribed();
            progress.chunked(6);
            reported.clear();

            // when
            progress.stepsDone(1);
            progress.stepsDone(3);
            progress.stepsDone(14);

            // then — 50 + 50×1/18 = 52.7…, 50 + 50×4/18 = 61.1…, 18/18 = 100
            assertThat(reported).containsExactly(52, 61, 100);
        }

        @Test
        void 창_수를_넘는_전사_완료는_45에서_멈춘다() {
            // given
            progress.windowsSliced(2);
            progress.windowTranscribed();
            progress.windowTranscribed();
            reported.clear();

            // when
            progress.windowTranscribed();

            // then
            assertThat(progress.percent()).isEqualTo(45);
            assertThat(reported).isEmpty();
        }
    }

    @Nested
    class 원문_형식 {

        @Test
        void 전사_형식과_같은_구간으로_원문을_받으면_45_청킹_50_청크_스텝은_50에서_100까지_오른다() {
            // given
            progress.prepared();
            progress.chunked(2);

            // when
            progress.stepsDone(1);
            progress.stepsDone(5);

            // then — 50 + 50×1/6 = 58.3…
            assertThat(reported).containsExactly(45, 50, 58, 100);
        }
    }

    // 생성·필터는 개념 묶음마다 병렬로 돈다(DEV-630) — 묶음 하나가 끝날 때 1/묶음 수 스텝씩 알린다
    @Nested
    class 분수_스텝 {

        @Test
        void 스텝을_분수로_알려도_전체_스텝_비율로_오른다() {
            // given
            progress.prepared();
            progress.chunked(1);
            reported.clear();

            // when
            progress.stepsDone(1);
            progress.stepsDone(0.5);
            progress.stepsDone(0.5);
            progress.stepsDone(1);

            // then — 50 + 50×(1, 1.5, 2, 3)/3
            assertThat(reported).containsExactly(66, 75, 83, 100);
        }
    }

    @Nested
    class 경계 {

        @Test
        void 전체_스텝을_넘는_완료는_100에서_멈추고_다시_알리지_않는다() {
            // given
            progress.prepared();
            progress.chunked(1);
            progress.stepsDone(3);
            reported.clear();

            // when
            progress.stepsDone(2);

            // then
            assertThat(progress.percent()).isEqualTo(100);
            assertThat(reported).isEmpty();
        }

        @Test
        void 청킹_전_스텝_완료는_무시한다() {
            // given
            progress.prepared();
            reported.clear();

            // when
            progress.stepsDone(1);

            // then
            assertThat(progress.percent()).isEqualTo(45);
            assertThat(reported).isEmpty();
        }

        @Test
        void NONE_은_신호를_받아도_아무것도_하지_않는다() {
            // when
            StagedProgress.NONE.prepared();
            StagedProgress.NONE.chunked(1);
            StagedProgress.NONE.stepsDone(3);

            // then
            assertThat(StagedProgress.NONE.percent()).isZero();
        }
    }
}
