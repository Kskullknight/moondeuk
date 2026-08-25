package kr.moondeuk.api.review.workbench.domain;

import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;

class SegmentBoundaryDetectorTest {

    private static final float[] X = {1f, 0f};
    private static final float[] Y = {0f, 1f};

    private static List<Integer> chars(int... values) {
        return java.util.Arrays.stream(values).boxed().toList();
    }

    private static void assertSegments(BoundaryPlan plan, int[]... expected) {
        assertThat(plan.segments()).hasSize(expected.length);
        for (int i = 0; i < expected.length; i++) {
            assertThat(plan.segments().get(i)).as("segment %d", i).containsExactly(expected[i]);
        }
    }

    @Nested
    class 파라미터_검증 {

        @Test
        void min이_target보다_크거나_target이_max보다_크면_예외다() {
            assertThatThrownBy(() -> new SegmentBoundaryDetector(10, 20, 11))
                    .isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() -> new SegmentBoundaryDetector(30, 20, 5))
                    .isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() -> new SegmentBoundaryDetector(10, 20, 0))
                    .isInstanceOf(IllegalArgumentException.class);
        }
    }

    @Nested
    class 컷_선택 {

        @Test
        void 청크가_하나면_단일_세그먼트다() {
            BoundaryPlan plan = new SegmentBoundaryDetector(10, 20, 1).detect(chars(50), List.of(X));

            assertSegments(plan, new int[]{0, 1});
            assertThat(plan.distances()).isEmpty();
        }

        @Test
        void 목표_크기가_문서보다_크면_컷이_없다() {
            // 30자 / target 100 → k=1
            BoundaryPlan plan = new SegmentBoundaryDetector(100, 200, 1).detect(chars(10, 10, 10), List.of(X, Y, X));

            assertSegments(plan, new int[]{0, 3});
            assertThat(plan.initialCuts()).isEmpty();
        }

        @Test
        void 거리_상위_k_1개가_컷이_된다() {
            // 40자 / target 20 → k=2 → 컷 1개. 거리 [0, 1, 0] → 인덱스 1 (청크1|청크2)
            BoundaryPlan plan = new SegmentBoundaryDetector(20, 100, 1)
                    .detect(chars(10, 10, 10, 10), List.of(X, X, Y, Y));

            assertThat(plan.distances()).containsExactly(0.0, 1.0, 0.0);
            assertThat(plan.initialCuts()).containsExactly(1);
            assertSegments(plan, new int[]{0, 2}, new int[]{2, 4});
        }

        @Test
        void 거리가_모두_같으면_앞쪽_인덱스를_우선한다() {
            BoundaryPlan plan = new SegmentBoundaryDetector(20, 100, 1)
                    .detect(chars(10, 10, 10, 10), List.of(X, X, X, X));

            assertThat(plan.initialCuts()).containsExactly(0);
            assertSegments(plan, new int[]{0, 1}, new int[]{1, 4});
        }

        @Test
        void 중앙값과_MAD가_기록된다() {
            // cos: X·(0.5,0.866)=0.5 → d=0.5, 다시 X → 0.5, X·Y → 1, Y·Y → 0 → [0.5, 0.5, 1, 0]
            float[] mid = {0.5f, 0.8660254f};
            BoundaryPlan plan = new SegmentBoundaryDetector(1000, 2000, 1)
                    .detect(chars(1, 1, 1, 1, 1), List.of(X, mid, X, Y, Y));

            assertThat(plan.median()).isCloseTo(0.5, within(1e-3));
            assertThat(plan.mad()).isCloseTo(0.25, within(1e-3));
        }
    }

    @Nested
    class 크기_보정 {

        @Test
        void max_초과_세그먼트는_내부_최대_거리에서_재분할된다() {
            // 30자 / target 15 → k=2 → 초기 컷은 d=[1, 0]의 0번. 남은 [1,3) 20자 > max 15 → 내부 최대 거리(1번)에서 재분할
            BoundaryPlan plan = new SegmentBoundaryDetector(15, 15, 1).detect(chars(10, 10, 10), List.of(X, Y, Y));

            assertThat(plan.initialCuts()).containsExactly(0);
            assertThat(plan.finalCuts()).containsExactly(0, 1);
            assertSegments(plan, new int[]{0, 1}, new int[]{1, 2}, new int[]{2, 3});
        }

        @Test
        void 단일_청크가_max를_넘으면_그대로_두고_기록한다() {
            // 55자 / target 20 → k=3 → n=2로 클램프 → 컷 1개. [0,1) 50자 > max 20이지만 청크 하나라 못 자른다
            BoundaryPlan plan = new SegmentBoundaryDetector(20, 20, 1).detect(chars(50, 5), List.of(X, X));

            assertSegments(plan, new int[]{0, 1}, new int[]{1, 2});
            assertThat(plan.oversizedSegments()).containsExactly(0);
        }

        @Test
        void min_미만_세그먼트는_경계_거리가_작은_이웃에_병합된다() {
            // 22자 / target 5 → k=5 → n=3으로 클램프 → 컷 2개 → 청크마다 세그먼트. 가운데(2자) < min 5.
            // 왼쪽 경계 거리 0(X·X), 오른쪽 1(X·Y) → 왼쪽에 병합
            BoundaryPlan plan = new SegmentBoundaryDetector(5, 100, 5).detect(chars(10, 2, 10), List.of(X, X, Y));

            assertSegments(plan, new int[]{0, 2}, new int[]{2, 3});
        }

        @Test
        void 이웃_거리가_같으면_앞쪽에_병합한다() {
            BoundaryPlan plan = new SegmentBoundaryDetector(5, 100, 5).detect(chars(10, 2, 10), List.of(X, X, X));

            assertSegments(plan, new int[]{0, 2}, new int[]{2, 3});
        }

        @Test
        void 끝_세그먼트는_유일한_이웃에_병합된다() {
            BoundaryPlan plan = new SegmentBoundaryDetector(5, 100, 5).detect(chars(2, 10, 10), List.of(Y, X, X));

            assertSegments(plan, new int[]{0, 2}, new int[]{2, 3});
        }

        @Test
        void 세그먼트가_하나뿐이면_min_미만이어도_병합할_곳이_없다() {
            BoundaryPlan plan = new SegmentBoundaryDetector(100, 200, 50).detect(chars(1, 1), List.of(X, X));

            assertSegments(plan, new int[]{0, 2});
        }
    }
}
