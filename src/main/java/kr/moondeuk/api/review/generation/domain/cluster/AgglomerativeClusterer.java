package kr.moondeuk.api.review.generation.domain.cluster;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

import kr.moondeuk.api.review.generation.domain.VectorMath;

// 응집형(agglomerative) 클러스터링 — cosine 거리·average linkage (DEV-417 채택 레시피, scikit-learn
// AgglomerativeClustering(metric="cosine", linkage="average")와 같은 정의). 순서를 무시하고 의미가 비슷한 청크를 묶는다.
// 거리 갱신은 Lance–Williams: d(i∪j, m) = (|i|·d(i,m) + |j|·d(j,m)) / (|i|+|j|). 동률은 낮은 (i, j) 쌍 우선 → 결정적.
// O(n³)이지만 n은 청크 수(수백)라 충분하다.
public final class AgglomerativeClusterer {

    private AgglomerativeClusterer() {
    }

    // k ≤ 1이면 전체 하나, k ≥ n이면 청크마다 하나
    public static ClusterPlan cluster(List<float[]> embeddings, int k) {
        int n = embeddings.size();
        if (n == 0) {
            return new ClusterPlan(List.of());
        }
        return toPlan(merge(distanceMatrix(embeddings), Math.max(1, Math.min(k, n)), null));
    }

    // 전부 하나가 될 때까지 병합하며 병합 거리(n−1개, 단조 증가)를 돌려준다 — 덴드로그램 급증점 k 산정 재료
    public static double[] mergeDistances(List<float[]> embeddings) {
        int n = embeddings.size();
        if (n <= 1) {
            return new double[0];
        }
        List<Double> heights = new ArrayList<>();
        merge(distanceMatrix(embeddings), 1, heights);
        return heights.stream().mapToDouble(Double::doubleValue).toArray();
    }

    // 덴드로그램 급증점 — 연속 병합 거리의 차이가 가장 큰 곳에서 잘랐을 때의 클러스터 수. [minK, maxK] 범위 안에서만 고르고
    // 동률이면 작은 k. 청크가 2개 이하이거나 범위가 비면 min(maxK, n) (최소 1).
    public static int suggestK(double[] mergeDistances, int minK, int maxK) {
        int n = mergeDistances.length + 1;
        int low = Math.max(2, minK);
        int high = Math.min(maxK, n - 1);
        if (n <= 2 || high < low) {
            return Math.max(1, Math.min(maxK, n));
        }
        int bestK = low;
        double bestGap = Double.NEGATIVE_INFINITY;
        for (int k = low; k <= high; k++) {
            int m = n - 1 - k;
            double gap = mergeDistances[m + 1] - mergeDistances[m];
            if (gap > bestGap) {
                bestGap = gap;
                bestK = k;
            }
        }
        return bestK;
    }

    // 이미 만들어진 묶음(예: Leiden 커뮤니티)이 상한을 넘을 때 중심 벡터끼리 응집형으로 target개까지 합친다
    public static ClusterPlan mergeClusters(List<float[]> embeddings, List<List<Integer>> clusters, int target) {
        if (clusters.size() <= target) {
            return new ClusterPlan(clusters);
        }
        List<float[]> centroids = clusters.stream().map(members -> centroid(embeddings, members)).toList();
        ClusterPlan grouped = cluster(centroids, target);
        List<List<Integer>> merged = new ArrayList<>();
        for (List<Integer> group : grouped.clusters()) {
            List<Integer> members = new ArrayList<>();
            group.forEach(index -> members.addAll(clusters.get(index)));
            merged.add(members.stream().sorted().toList());
        }
        merged.sort(Comparator.comparingInt(cluster -> cluster.get(0)));
        return new ClusterPlan(merged);
    }

    static float[] centroid(List<float[]> embeddings, List<Integer> members) {
        int dimension = embeddings.get(members.get(0)).length;
        float[] centroid = new float[dimension];
        for (int index : members) {
            float[] vector = embeddings.get(index);
            for (int d = 0; d < dimension; d++) {
                centroid[d] += vector[d] / members.size();
            }
        }
        return centroid;
    }

    private static double[][] distanceMatrix(List<float[]> embeddings) {
        int n = embeddings.size();
        double[][] distance = new double[n][n];
        for (int i = 0; i < n; i++) {
            for (int j = i + 1; j < n; j++) {
                distance[i][j] = 1 - VectorMath.cosine(embeddings.get(i), embeddings.get(j));
                distance[j][i] = distance[i][j];
            }
        }
        return distance;
    }

    // target개가 남을 때까지 최소 거리 쌍을 병합한다. heights가 있으면 병합 거리를 순서대로 기록한다.
    private static List<List<Integer>> merge(double[][] distance, int target, List<Double> heights) {
        int n = distance.length;
        List<List<Integer>> members = new ArrayList<>();
        boolean[] alive = new boolean[n];
        for (int i = 0; i < n; i++) {
            List<Integer> single = new ArrayList<>();
            single.add(i);
            members.add(single);
            alive[i] = true;
        }
        int aliveCount = n;
        while (aliveCount > target) {
            int bestI = -1;
            int bestJ = -1;
            double best = Double.POSITIVE_INFINITY;
            for (int i = 0; i < n; i++) {
                if (!alive[i]) {
                    continue;
                }
                for (int j = i + 1; j < n; j++) {
                    if (alive[j] && distance[i][j] < best) {
                        best = distance[i][j];
                        bestI = i;
                        bestJ = j;
                    }
                }
            }
            int sizeI = members.get(bestI).size();
            int sizeJ = members.get(bestJ).size();
            for (int m = 0; m < n; m++) {
                if (alive[m] && m != bestI && m != bestJ) {
                    double merged = (sizeI * distance[bestI][m] + sizeJ * distance[bestJ][m]) / (sizeI + sizeJ);
                    distance[bestI][m] = merged;
                    distance[m][bestI] = merged;
                }
            }
            members.get(bestI).addAll(members.get(bestJ));
            alive[bestJ] = false;
            aliveCount--;
            if (heights != null) {
                heights.add(best);
            }
        }
        List<List<Integer>> clusters = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            if (alive[i]) {
                clusters.add(members.get(i).stream().sorted().toList());
            }
        }
        return clusters;
    }

    private static ClusterPlan toPlan(List<List<Integer>> clusters) {
        List<List<Integer>> sorted = new ArrayList<>(clusters);
        sorted.sort(Comparator.comparingInt(cluster -> cluster.get(0)));
        return new ClusterPlan(sorted);
    }
}
