package kr.moondeuk.api.review.workbench.domain.rotation;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.Test;

class RotationMethodTest {

    @Test
    void 절대_판정_정답은_원본_보정각에서_돌린_각도를_뺀_시계_보정각() {
        // 원본이 정방향(base 0)일 때 시계 90 돌리면 시계 270 을 더 돌려야 정방향
        assertThat(RotationMethod.absoluteExpected(0, 0)).isEqualTo("0");
        assertThat(RotationMethod.absoluteExpected(0, 90)).isEqualTo("270");
        assertThat(RotationMethod.absoluteExpected(0, 180)).isEqualTo("180");
        assertThat(RotationMethod.absoluteExpected(0, 270)).isEqualTo("90");
        // 원본 자체가 누워 있어 시계 90 을 돌려야 정방향(base 90)이면, 원본 그대로가 90 정답
        assertThat(RotationMethod.absoluteExpected(90, 0)).isEqualTo("90");
        assertThat(RotationMethod.absoluteExpected(90, 90)).isEqualTo("0");
    }

    @Test
    void 비교_시험은_정답_칸에만_정방향_회전각이_온다() {
        assertThat(RotationMethod.cellRotations(0, 0)).containsExactly(0, 90, 180, 270);
        assertThat(RotationMethod.cellRotations(0, 2)).containsExactly(180, 270, 0, 90);
        // base 270: 원본을 시계 270 돌려야 정방향 → 정답 칸(1)이 270
        List<Integer> cells = RotationMethod.cellRotations(270, 1);
        assertThat(cells.get(1)).isEqualTo(270);
        assertThat(cells).containsExactlyInAnyOrder(0, 90, 180, 270);
        assertThat(RotationMethod.compareExpected(1)).isEqualTo("B");
    }

    @Test
    void 선택지_값은_답_순서_뒤에_unreadable() {
        assertThat(RotationMethod.ABSOLUTE.choiceValues()).containsExactly("0", "90", "180", "270", "unreadable");
        assertThat(RotationMethod.COMPARE.choiceValues()).containsExactly("A", "B", "C", "D", "unreadable");
    }
}
