package kr.moondeuk.api.review.generation.domain.sentence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import org.junit.jupiter.api.Test;

// 경계 거리 신호 — window=1 은 인접 쌍, window≥2 는 앞뒤 창 평균 벡터의 코사인 거리
class WindowDistancesTest {

    private static final float[] X = {1f, 0f};
    private static final float[] Y = {0f, 1f};

    @Test
    void 창_1_은_인접_쌍의_코사인_거리() {
        double[] d = WindowDistances.compute(List.of(X, X, Y, Y), 1);

        assertThat(d).hasSize(3);
        assertThat(d[0]).isCloseTo(0.0, within(1e-9));
        assertThat(d[1]).isCloseTo(1.0, within(1e-9));
        assertThat(d[2]).isCloseTo(0.0, within(1e-9));
    }

    @Test
    void 창_2_는_앞뒤_두_단위_평균을_비교해_외딴_조각_하나의_튐을_줄인다() {
        // X X Y X X — 가운데 Y 하나가 노이즈. 인접 거리는 1·2 경계가 모두 1.0 이지만 창 2 는 평균이 섞여 낮아진다
        List<float[]> noisy = List.of(X, X, Y, X, X);
        double[] adjacent = WindowDistances.compute(noisy, 1);
        double[] windowed = WindowDistances.compute(noisy, 2);

        assertThat(adjacent[1]).isCloseTo(1.0, within(1e-9));
        assertThat(windowed[1]).isLessThan(adjacent[1]);
        assertThat(windowed).hasSize(4);
    }

    @Test
    void 끝단은_있는_만큼만_평균하고_단위가_하나면_거리가_없다() {
        assertThat(WindowDistances.compute(List.of(X, Y), 3)).hasSize(1).containsExactly(new double[] {1.0}, within(1e-9));
        assertThat(WindowDistances.compute(List.of(X), 2)).isEmpty();
        assertThatThrownBy(() -> WindowDistances.compute(List.of(X, Y), 0)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void 경계_하나의_거리는_전체_계산의_같은_자리와_비트까지_같다() {
        // 증분 청킹(DEV-694)이 받은 만큼만으로 경계 하나씩 계산한다 — 배치와 결과가 갈리지 않도록 같은 산식이어야 한다
        Random random = new Random(7);
        List<float[]> embeddings = new ArrayList<>();
        for (int i = 0; i < 12; i++) {
            float[] v = new float[8];
            for (int d = 0; d < v.length; d++) {
                v[d] = (float) random.nextGaussian();
            }
            embeddings.add(v);
        }

        for (int window = 1; window <= 3; window++) {
            double[] all = WindowDistances.compute(embeddings, window);
            for (int i = 0; i < all.length; i++) {
                assertThat(WindowDistances.distanceAt(embeddings, i, window)).isEqualTo(all[i]);
            }
        }
    }

    @Test
    void 경계_하나의_거리는_받은_목록의_끝에서_오른쪽_평균을_자른다() {
        // X X | Y — 창 3 이어도 오른쪽은 있는 만큼(Y 하나)만 평균한다
        double d = WindowDistances.distanceAt(List.of(X, X, Y), 1, 3);

        assertThat(d).isCloseTo(1.0, within(1e-9));
    }
}
