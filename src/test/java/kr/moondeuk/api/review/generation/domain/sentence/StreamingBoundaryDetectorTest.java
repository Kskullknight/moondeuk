package kr.moondeuk.api.review.generation.domain.sentence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;

import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

// 스트리밍 경계 판정(DEV-693) — 전역 백분위 없이 문장이 도착하는 순서대로 판정한다.
// 누적이 max 를 넘으면 열린 구간 안에서 거리가 가장 큰 경계에서 끊고, min 미만은 보류 중인 왼쪽 세그먼트에 붙인다.
// 세그먼트 하나를 보류하는 1단계 지연 덕에 왼쪽 병합이 가능하고, 착수 가능 창(availableAt)은 다음 세그먼트가 방출된 창이다.
class StreamingBoundaryDetectorTest {

    private static List<Integer> ints(int... values) {
        return java.util.Arrays.stream(values).boxed().toList();
    }

    private static void assertSegments(StreamingPlan plan, int[]... expected) {
        assertThat(plan.segments()).hasSize(expected.length);
        for (int i = 0; i < expected.length; i++) {
            assertThat(plan.segments().get(i)).as("segment %d", i).containsExactly(expected[i]);
        }
    }

    @Nested
    class 파라미터_검증 {

        @Test
        void min은_1_이상_max_이하여야_한다() {
            assertThatThrownBy(() -> new StreamingBoundaryDetector(100, 0, 0))
                    .isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() -> new StreamingBoundaryDetector(100, 101, 0))
                    .isInstanceOf(IllegalArgumentException.class);
        }

        @Test
        void 판정_글자_수는_max_이상이어야_한다() {
            assertThatThrownBy(() -> new StreamingBoundaryDetector(100, 1, 0, 99))
                    .isInstanceOf(IllegalArgumentException.class);
        }

        @Test
        void 거리_수는_문장_수_1_이고_도착_창_수는_문장_수와_같아야_한다() {
            StreamingBoundaryDetector detector = new StreamingBoundaryDetector(100, 1, 0);

            assertThatThrownBy(() -> detector.detect(ints(10, 10), new double[]{0, 0}, ints(0, 0)))
                    .isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() -> detector.detect(ints(10, 10), new double[]{0}, ints(0)))
                    .isInstanceOf(IllegalArgumentException.class);
        }

        @Test
        void 문장이_없으면_빈_계획이다() {
            // when
            StreamingPlan plan = new StreamingBoundaryDetector(100, 1, 0).detect(ints(), new double[0], ints());

            // then
            assertThat(plan.segments()).isEmpty();
            assertThat(plan.finalCuts()).isEmpty();
            assertThat(plan.availableAt()).isEmpty();
        }
    }

    @Nested
    class max_처리 {

        @Test
        void 전부_max_이하면_세그먼트_하나이고_마지막_창에_착수한다() {
            // given
            StreamingBoundaryDetector detector = new StreamingBoundaryDetector(100, 1, 0);

            // when
            StreamingPlan plan = detector.detect(ints(10, 10, 10), new double[]{0.9, 0.9}, ints(0, 0, 1));

            // then
            assertSegments(plan, new int[]{0, 3});
            assertThat(plan.maxCuts()).isEmpty();
            assertThat(plan.finalCuts()).isEmpty();
            assertThat(plan.availableAt()).containsExactly(1);
            assertThat(plan.emittedAt()).containsExactly(1);
        }

        @Test
        void 누적이_max를_넘으면_열린_구간_안_최대_거리에서_끊고_나머지를_이어_쌓는다() {
            // given — max 25. 문장 3 도착 시 누적 30 > 25 → 경계 0·1 중 최대(1)에서 끊음. 문장 5 도착 시 [2,4] 30 → 경계 2·3 중 3
            StreamingBoundaryDetector detector = new StreamingBoundaryDetector(25, 1, 0);

            // when
            StreamingPlan plan = detector.detect(ints(10, 10, 10, 10, 10, 10), new double[]{0, 1, 0, 1, 0},
                    ints(0, 0, 1, 1, 2, 3));

            // then
            assertSegments(plan, new int[]{0, 2}, new int[]{2, 4}, new int[]{4, 6});
            assertThat(plan.maxCuts()).containsExactly(1, 3);
            // 판정 시점 — 경계 1 은 문장 3(index 2) 도착에, 경계 3 은 문장 5(index 4) 도착에 결정
            assertThat(plan.maxCutDecidedAt()).containsExactly(2, 4);
            assertThat(plan.finalCuts()).containsExactly(1, 3);
            // 세그먼트 k 는 k+1 이 방출된 창에 착수 — [0,2) 는 [2,4) 가 방출된 창 2, 나머지는 문서 끝(창 3)
            assertThat(plan.availableAt()).containsExactly(2, 3, 3);
            // 닫힌 창 — [0,2) 는 문장 3(창 1)이 와서, [2,4) 는 문장 5(창 2)가 와서, [4,6) 은 문서 끝(창 3)
            assertThat(plan.emittedAt()).containsExactly(1, 2, 3);
        }

        @Test
        void 최대_거리가_같으면_앞쪽_경계를_고른다() {
            // given
            StreamingBoundaryDetector detector = new StreamingBoundaryDetector(25, 1, 0);

            // when
            StreamingPlan plan = detector.detect(ints(10, 10, 10), new double[]{0.5, 0.5}, ints(0, 0, 0));

            // then
            assertSegments(plan, new int[]{0, 1}, new int[]{1, 3});
            assertThat(plan.maxCuts()).containsExactly(0);
        }

        @Test
        void 끊고_남은_구간이_여전히_max를_넘으면_다시_끊고_문장_하나가_넘으면_기록만_한다() {
            // given — max 30. 50자 문장이 오면 [5,5,5,50] 65 → 경계 0(0.9)에서 끊음 → [5,5,50] 60 → 경계 2(0.2)에서 끊음 → [50] 은 못 자름
            StreamingBoundaryDetector detector = new StreamingBoundaryDetector(30, 1, 0);

            // when
            StreamingPlan plan = detector.detect(ints(5, 5, 5, 50), new double[]{0.9, 0.1, 0.2}, ints(0, 0, 0, 0));

            // then
            assertSegments(plan, new int[]{0, 1}, new int[]{1, 3}, new int[]{3, 4});
            assertThat(plan.maxCuts()).containsExactly(0, 2);
            // 두 컷 모두 50자 문장(index 3) 도착에 연달아 결정
            assertThat(plan.maxCutDecidedAt()).containsExactly(3, 3);
            assertThat(plan.oversizedSegments()).containsExactly(2);
        }
    }

    @Nested
    class 판정_창 {

        @Test
        void 판정_글자_수가_max보다_크면_그만큼_쌓인_뒤_창을_top_down으로_쪼개_마지막_조각만_열어_둔다() {
            // given — max 25, 판정 45. 문장 5(index 4) 도착에 누적 50 > 45 → 창 [0,5) 를 argmax 로 이등분: 경계 1(1.0) → [0,2) 20 ok,
            // [2,5) 30 > 25 → 경계 3(0.5) → [2,4) 20, [4,5) 10. 앞 두 조각 방출, [4,5) 는 열어 둠 → 문서 끝에 [4,6)
            StreamingBoundaryDetector detector = new StreamingBoundaryDetector(25, 1, 0, 45);

            // when
            StreamingPlan plan = detector.detect(ints(10, 10, 10, 10, 10, 10), new double[]{0, 1, 0, 0.5, 0},
                    ints(0, 0, 1, 1, 2, 3));

            // then
            assertSegments(plan, new int[]{0, 2}, new int[]{2, 4}, new int[]{4, 6});
            assertThat(plan.maxCuts()).containsExactly(1, 3);
            // 두 컷 모두 문장 5(index 4) 도착에 결정 — 판정 창이 커서 경계 1 도 더 늦게, 더 넓은 문맥에서 골랐다
            assertThat(plan.maxCutDecidedAt()).containsExactly(4, 4);
            assertThat(plan.emittedAt()).containsExactly(2, 2, 3);
            assertThat(plan.availableAt()).containsExactly(2, 3, 3);
        }

        @Test
        void 판정_창이_커도_방출_조각은_max를_넘지_않는다() {
            // given — max 20, 판정 60. 문장 6 도착에 60 → 아직 초과 아님, 문장 7 도착에 70 > 60 → 창 [0,7) 를 20 이하로 쪼갬
            StreamingBoundaryDetector detector = new StreamingBoundaryDetector(20, 1, 0, 60);

            // when
            StreamingPlan plan = detector.detect(ints(10, 10, 10, 10, 10, 10, 10),
                    new double[]{0.1, 0.9, 0.2, 0.8, 0.3, 0.7}, ints(0, 0, 0, 0, 0, 0, 0));

            // then — 이등분: 경계 1(0.9) → [0,2) ok, [2,7) 50 → 경계 3(0.8) → [2,4) ok, [4,7) 30 → 경계 5(0.7) → [4,6) ok, [6,7) 열림
            assertSegments(plan, new int[]{0, 2}, new int[]{2, 4}, new int[]{4, 6}, new int[]{6, 7});
            assertThat(plan.maxCuts()).containsExactly(1, 3, 5);
            assertThat(plan.maxCutDecidedAt()).containsExactly(6, 6, 6);
        }

        @Test
        void 판정_글자_수를_주지_않으면_max와_같아_기존과_같다() {
            // given
            StreamingPlan a = new StreamingBoundaryDetector(25, 1, 0).detect(ints(10, 10, 10, 10, 10, 10),
                    new double[]{0, 1, 0, 1, 0}, ints(0, 0, 1, 1, 2, 3));
            StreamingPlan b = new StreamingBoundaryDetector(25, 1, 0, 25).detect(ints(10, 10, 10, 10, 10, 10),
                    new double[]{0, 1, 0, 1, 0}, ints(0, 0, 1, 1, 2, 3));

            // then
            assertThat(b).usingRecursiveComparison().isEqualTo(a);
        }
    }

    @Nested
    class 고정_임계_컷 {

        @Test
        void tau가_0이면_거리_컷이_없다() {
            // when
            StreamingPlan plan = new StreamingBoundaryDetector(100, 1, 0)
                    .detect(ints(10, 10), new double[]{0.99}, ints(0, 0));

            // then
            assertThat(plan.tauCuts()).isEmpty();
            assertSegments(plan, new int[]{0, 2});
        }

        @Test
        void 경계_거리가_tau를_초과하면_그_자리에서_바로_닫는다() {
            // given — tau 0.5. 경계 1(0.6)만 초과, 경계 0(0.5)은 동률이라 제외
            StreamingBoundaryDetector detector = new StreamingBoundaryDetector(100, 1, 0.5);

            // when
            StreamingPlan plan = detector.detect(ints(10, 10, 10), new double[]{0.5, 0.6}, ints(0, 1, 1));

            // then
            assertThat(plan.tauCuts()).containsExactly(1);
            // 경계 1 의 거리는 문장 3(index 2)이 도착해야 알 수 있다
            assertThat(plan.tauCutDecidedAt()).containsExactly(2);
            assertSegments(plan, new int[]{0, 2}, new int[]{2, 3});
            assertThat(plan.availableAt()).containsExactly(1, 1);
        }
    }

    @Nested
    class min_병합 {

        @Test
        void min_미만_세그먼트는_보류_중인_왼쪽에_붙는다() {
            // given — tau 0.5 로 경계마다 닫힘. [2,3) 2자 < min 5 → 보류 중이던 [1,2) 에 병합
            StreamingBoundaryDetector detector = new StreamingBoundaryDetector(100, 5, 0.5);

            // when
            StreamingPlan plan = detector.detect(ints(10, 10, 2, 10), new double[]{0.9, 0.9, 0.9}, ints(0, 0, 0, 0));

            // then
            assertSegments(plan, new int[]{0, 1}, new int[]{1, 3}, new int[]{3, 4});
            assertThat(plan.tauCuts()).containsExactly(0, 1, 2);
            assertThat(plan.mergedCuts()).containsExactly(1);
            assertThat(plan.finalCuts()).containsExactly(0, 2);
        }

        @Test
        void 문서_첫_세그먼트가_min_미만이면_다음_세그먼트_앞에_붙는다() {
            // given
            StreamingBoundaryDetector detector = new StreamingBoundaryDetector(100, 5, 0.5);

            // when
            StreamingPlan plan = detector.detect(ints(2, 10, 10), new double[]{0.9, 0.9}, ints(0, 0, 0));

            // then
            assertSegments(plan, new int[]{0, 2}, new int[]{2, 3});
            assertThat(plan.mergedCuts()).containsExactly(0);
            assertThat(plan.finalCuts()).containsExactly(1);
        }

        @Test
        void 병합된_세그먼트의_착수는_다음_세그먼트가_방출된_창이다() {
            // given — [0,1) 은 [1,2) 가 방출된 창 2 에 착수, [2,3) 은 창 2 에서 왼쪽에 붙고, 마지막 [3,4) 가 창 3 에서 방출되며 보류분이 착수된다
            StreamingBoundaryDetector detector = new StreamingBoundaryDetector(100, 5, 0.5);

            // when
            StreamingPlan plan = detector.detect(ints(10, 10, 2, 10), new double[]{0.9, 0.9, 0.9}, ints(0, 1, 2, 3));

            // then
            assertThat(plan.availableAt()).containsExactly(2, 3, 3);
            // 닫힌 창 — [0,1) 은 문장 2(창 1) 도착에, [1,3) 은 문장 4(창 3) 도착에 [2,3) 이 붙어 최종 모양, [3,4) 는 문서 끝 창 3
            assertThat(plan.emittedAt()).containsExactly(1, 3, 3);
        }

        @Test
        void 세그먼트가_하나뿐이면_min_미만이어도_그대로다() {
            // when
            StreamingPlan plan = new StreamingBoundaryDetector(100, 50, 0).detect(ints(2, 2), new double[]{0}, ints(0, 0));

            // then
            assertSegments(plan, new int[]{0, 2});
            assertThat(plan.mergedCuts()).isEmpty();
        }
    }
}
