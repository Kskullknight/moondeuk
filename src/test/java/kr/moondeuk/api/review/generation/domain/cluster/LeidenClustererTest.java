package kr.moondeuk.api.review.generation.domain.cluster;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.Test;

class LeidenClustererTest {

    private static final float[] X = {1f, 0f};

    private static float[] angle(double degrees) {
        double rad = Math.toRadians(degrees);
        return new float[]{(float) Math.cos(rad), (float) Math.sin(rad)};
    }

    @Test
    void 뚜렷한_두_군집은_두_커뮤니티가_된다() {
        // 0°~9° 네 개, 80°~89° 네 개 — 이웃 3개면 같은 군집끼리만 연결된다
        List<float[]> vectors = List.of(angle(0), angle(3), angle(6), angle(9),
                angle(80), angle(83), angle(86), angle(89));
        ClusterPlan plan = LeidenClusterer.cluster(vectors, 3, 1.0);
        assertThat(plan.clusters()).containsExactly(List.of(0, 1, 2, 3), List.of(4, 5, 6, 7));
    }

    @Test
    void 같은_입력은_같은_결과다() {
        List<float[]> vectors = List.of(angle(0), angle(3), angle(6), angle(40), angle(43), angle(46),
                angle(80), angle(83), angle(86));
        ClusterPlan first = LeidenClusterer.cluster(vectors, 2, 1.0);
        ClusterPlan second = LeidenClusterer.cluster(vectors, 2, 1.0);
        assertThat(first).isEqualTo(second);
        assertThat(first.size()).isEqualTo(3);
    }

    @Test
    void 커뮤니티는_항상_간선으로_이어져_있고_모든_청크가_속한다() {
        List<float[]> vectors = List.of(angle(0), angle(3), angle(6), angle(9),
                angle(80), angle(83), angle(86), angle(89));
        ClusterPlan plan = LeidenClusterer.cluster(vectors, 3, 1.0);
        assertThat(plan.clusters().stream().flatMap(List::stream).sorted().toList())
                .containsExactly(0, 1, 2, 3, 4, 5, 6, 7);
    }

    @Test
    void 한_개_또는_빈_입력과_전부_같은_벡터를_처리한다() {
        assertThat(LeidenClusterer.cluster(List.of(), 10, 1.0).clusters()).isEmpty();
        assertThat(LeidenClusterer.cluster(List.of(X), 10, 1.0).clusters()).containsExactly(List.of(0));
        assertThat(LeidenClusterer.cluster(List.of(X, X, X), 10, 1.0).clusters()).containsExactly(List.of(0, 1, 2));
    }
}
