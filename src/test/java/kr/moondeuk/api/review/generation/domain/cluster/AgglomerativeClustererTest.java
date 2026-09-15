package kr.moondeuk.api.review.generation.domain.cluster;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.Test;

class AgglomerativeClustererTest {

    private static final float[] X = {1f, 0f};
    private static final float[] Y = {0f, 1f};

    private static float[] angle(double degrees) {
        double rad = Math.toRadians(degrees);
        return new float[]{(float) Math.cos(rad), (float) Math.sin(rad)};
    }

    @Test
    void 가까운_벡터끼리_묶인다() {
        ClusterPlan plan = AgglomerativeClusterer.cluster(List.of(X, Y, X, Y), 2);
        assertThat(plan.clusters()).containsExactly(List.of(0, 2), List.of(1, 3));
    }

    @Test
    void average_linkage는_평균_거리로_병합한다() {
        // 0°·21°·40°·44°: r-s(4°) 먼저 병합. q(21°)는 p와 21°, {r,s}와 평균 21°(19°·23°)라
        // average는 p-q(0.0664) < q-{rs}(0.0670)로 {p,q},{r,s}. single이라면 q-r 19°가 더 가까워 {p},{q,r,s}가 된다.
        ClusterPlan plan = AgglomerativeClusterer.cluster(
                List.of(angle(0), angle(21), angle(40), angle(44)), 2);
        assertThat(plan.clusters()).containsExactly(List.of(0, 1), List.of(2, 3));
    }

    @Test
    void 동률은_낮은_인덱스_쌍부터_병합해_결정적이다() {
        // 전부 같은 벡터 → 거리 0 동률. (0,1) → ({0,1},2) 순으로 병합
        ClusterPlan plan = AgglomerativeClusterer.cluster(List.of(X, X, X, X), 2);
        assertThat(plan.clusters()).containsExactly(List.of(0, 1, 2), List.of(3));
    }

    @Test
    void k가_1이면_전체_하나_k가_n_이상이면_청크마다_하나다() {
        assertThat(AgglomerativeClusterer.cluster(List.of(X, Y, X), 1).clusters())
                .containsExactly(List.of(0, 1, 2));
        assertThat(AgglomerativeClusterer.cluster(List.of(X, Y, X), 5).clusters())
                .containsExactly(List.of(0), List.of(1), List.of(2));
        assertThat(AgglomerativeClusterer.cluster(List.of(X, Y), 0).clusters())
                .containsExactly(List.of(0, 1));
    }

    @Test
    void 병합_거리는_n_1개이고_단조_증가한다() {
        double[] heights = AgglomerativeClusterer.mergeDistances(List.of(X, X, Y, Y));
        // (0,1) 거리 0 → (2,3) 거리 0 → {01}·{23} 거리 1
        assertThat(heights).hasSize(3);
        assertThat(heights[0]).isEqualTo(0.0);
        assertThat(heights[1]).isEqualTo(0.0);
        assertThat(heights[2]).isCloseTo(1.0, org.assertj.core.data.Offset.offset(1e-6));
        assertThat(AgglomerativeClusterer.mergeDistances(List.of(X))).isEmpty();
    }

    @Test
    void 급증점_k는_병합_거리_차이가_가장_큰_곳이고_범위_안에서만_고른다() {
        // heights [0, 0, 1]: 2번째→3번째 병합 사이 gap 1 → 그 지점의 클러스터 수 = 4−1−1 = 2
        assertThat(AgglomerativeClusterer.suggestK(new double[]{0, 0, 1}, 2, 25)).isEqualTo(2);
        // 상한이 3이면 후보 k ∈ [2,3]. gap(k=3)=0, gap(k=2)=1 → 2. 상한 1이면 범위가 비어 1
        assertThat(AgglomerativeClusterer.suggestK(new double[]{0, 0, 1}, 2, 3)).isEqualTo(2);
        assertThat(AgglomerativeClusterer.suggestK(new double[]{0, 0, 1}, 2, 1)).isEqualTo(1);
        // 동률은 작은 k. 청크 2개 이하는 min(maxK, n)
        assertThat(AgglomerativeClusterer.suggestK(new double[]{0.1, 0.2, 0.3, 0.4}, 2, 25)).isEqualTo(2);
        assertThat(AgglomerativeClusterer.suggestK(new double[]{0.5}, 2, 25)).isEqualTo(2);
        assertThat(AgglomerativeClusterer.suggestK(new double[0], 2, 25)).isEqualTo(1);
    }

    @Test
    void 묶음이_상한을_넘으면_중심_벡터끼리_합쳐_상한까지_줄인다() {
        List<float[]> vectors = List.of(angle(0), angle(5), angle(85), angle(90));
        List<List<Integer>> four = List.of(List.of(0), List.of(1), List.of(2), List.of(3));
        ClusterPlan merged = AgglomerativeClusterer.mergeClusters(vectors, four, 2);
        assertThat(merged.clusters()).containsExactly(List.of(0, 1), List.of(2, 3));
        // 상한 이하면 그대로
        assertThat(AgglomerativeClusterer.mergeClusters(vectors, four, 4).clusters()).isEqualTo(four);
    }

    @Test
    void 입력이_비면_빈_계획이다() {
        assertThat(AgglomerativeClusterer.cluster(List.of(), 3).clusters()).isEmpty();
    }

    @Test
    void 클러스터는_문서_순서로_정렬된다() {
        // Y가 0번에 오면 최소 인덱스 기준 정렬로 {0,3},{1,2}
        ClusterPlan plan = AgglomerativeClusterer.cluster(List.of(Y, X, X, Y), 2);
        assertThat(plan.clusters()).containsExactly(List.of(0, 3), List.of(1, 2));
    }
}
