package kr.moondeuk.api.review.generation.application.rotation;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Collections;
import java.util.List;

import org.junit.jupiter.api.Test;

class RotationSamplePlanTest {

    private static List<Boolean> portrait(int pages) {
        return Collections.nCopies(pages, false);
    }

    @Test
    void 앞뒤를_포함해_균등하게_5쪽을_고른다() {
        assertThat(RotationSamplePlan.of(portrait(100), 5).pages()).containsExactly(1, 26, 51, 75, 100);
        assertThat(RotationSamplePlan.of(portrait(9), 5).pages()).containsExactly(1, 3, 5, 7, 9);
    }

    @Test
    void 표본_쪽수가_1이면_첫_쪽만_고른다() {
        assertThat(RotationSamplePlan.of(portrait(9), 1).pages()).containsExactly(1);
    }

    @Test
    void 문서가_표본보다_작으면_전체를_고른다() {
        assertThat(RotationSamplePlan.of(portrait(3), 5).pages()).containsExactly(1, 2, 3);
    }

    @Test
    void 다수와_가로세로_방향이_다른_쪽을_쪽_순서로_더한다() {
        List<Boolean> landscape = new java.util.ArrayList<>(portrait(9));
        landscape.set(3, true);

        assertThat(RotationSamplePlan.of(landscape, 5).pages()).containsExactly(1, 3, 4, 5, 7, 9);
    }

    @Test
    void 가로가_다수인_문서는_세로_쪽을_더한다() {
        List<Boolean> landscape = new java.util.ArrayList<>(Collections.nCopies(9, true));
        landscape.set(1, false);

        assertThat(RotationSamplePlan.of(landscape, 5).pages()).containsExactly(1, 2, 3, 5, 7, 9);
    }
}
