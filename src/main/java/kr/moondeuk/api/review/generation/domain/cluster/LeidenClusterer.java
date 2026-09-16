package kr.moondeuk.api.review.generation.domain.cluster;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import kr.moondeuk.api.review.generation.domain.VectorMath;

// kNN 그래프 + 모듈성 커뮤니티 탐지 — k를 정하지 않고 "누가 누구와 상대적으로 가까운가"만으로 묶음 수가 나온다 (DEV-417 후속 후보).
// 절대 거리를 쓰지 않아 평탄한 임베딩 분포(실루엣 붕괴)에 강하고, 노이즈 없이 모든 청크가 어느 커뮤니티엔가 속한다.
//
// 구현: Louvain 국소 이동(모듈성 이득, 해상도 γ) → Leiden식 정제(커뮤니티를 연결 성분으로 분할해 끊어진 커뮤니티 금지) → 축소 반복.
// 정점을 인덱스 순으로 처리하고 무작위성이 없어 같은 입력에 같은 결과. 간선 가중치는 코사인 유사도(0 이하는 간선 없음).
public final class LeidenClusterer {

    private static final double EPSILON = 1e-12;
    private static final int MAX_PASSES = 100;

    private LeidenClusterer() {
    }

    // neighbors: 정점당 이웃 수(청크 수−1 이하로 자름), resolution: 클수록 잘게 나뉨(기본 1.0)
    public static ClusterPlan cluster(List<float[]> embeddings, int neighbors, double resolution) {
        int n = embeddings.size();
        if (n == 0) {
            return new ClusterPlan(List.of());
        }
        if (n == 1) {
            return new ClusterPlan(List.of(List.of(0)));
        }
        Graph graph = knnGraph(embeddings, Math.max(1, Math.min(neighbors, n - 1)));
        List<List<Integer>> membership = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            membership.add(List.of(i));
        }
        while (true) {
            int[] community = localMoving(graph, resolution);
            List<List<Integer>> refined = connectedComponents(graph, community);
            if (refined.size() == graph.size()) {
                break;
            }
            List<List<Integer>> current = membership;
            List<List<Integer>> nextMembership = new ArrayList<>();
            for (List<Integer> group : refined) {
                List<Integer> members = new ArrayList<>();
                for (int node : group) {
                    members.addAll(current.get(node));
                }
                nextMembership.add(members.stream().sorted().toList());
            }
            membership = nextMembership;
            graph = aggregate(graph, refined);
        }
        List<List<Integer>> clusters = new ArrayList<>(membership);
        clusters.sort(Comparator.comparingInt(cluster -> cluster.get(0)));
        return new ClusterPlan(clusters);
    }

    // 무방향 가중 그래프 — adjacency[i]는 이웃 → 가중치, selfLoop는 축소 노드 내부 간선 합
    private static final class Graph {
        final List<Map<Integer, Double>> adjacency;
        final double[] selfLoop;

        Graph(int n) {
            adjacency = new ArrayList<>(n);
            for (int i = 0; i < n; i++) {
                adjacency.add(new LinkedHashMap<>());
            }
            selfLoop = new double[n];
        }

        int size() {
            return adjacency.size();
        }

        void addEdge(int i, int j, double weight) {
            adjacency.get(i).merge(j, weight, Math::max);
            adjacency.get(j).merge(i, weight, Math::max);
        }

        double degree(int i) {
            double sum = 2 * selfLoop[i];
            for (double weight : adjacency.get(i).values()) {
                sum += weight;
            }
            return sum;
        }

        double totalWeight() {
            double sum = 0;
            for (int i = 0; i < size(); i++) {
                sum += degree(i);
            }
            return sum / 2;
        }
    }

    private static Graph knnGraph(List<float[]> embeddings, int neighbors) {
        int n = embeddings.size();
        Graph graph = new Graph(n);
        for (int i = 0; i < n; i++) {
            List<int[]> order = new ArrayList<>();
            double[] similarity = new double[n];
            for (int j = 0; j < n; j++) {
                if (j != i) {
                    similarity[j] = VectorMath.cosine(embeddings.get(i), embeddings.get(j));
                    order.add(new int[]{j});
                }
            }
            order.sort(Comparator.<int[]>comparingDouble(a -> -similarity[a[0]]).thenComparingInt(a -> a[0]));
            for (int rank = 0; rank < neighbors && rank < order.size(); rank++) {
                int j = order.get(rank)[0];
                if (similarity[j] > 0) {
                    graph.addEdge(i, j, similarity[j]);
                }
            }
        }
        return graph;
    }

    // Louvain 1단계 — 정점을 인덱스 순으로 돌며 모듈성 이득이 양수인 이웃 커뮤니티로 옮긴다. 이동이 없을 때까지 반복.
    private static int[] localMoving(Graph graph, double resolution) {
        int n = graph.size();
        double m = graph.totalWeight();
        double[] degree = new double[n];
        double[] communityTotal = new double[n];
        int[] community = new int[n];
        for (int i = 0; i < n; i++) {
            degree[i] = graph.degree(i);
            community[i] = i;
            communityTotal[i] = degree[i];
        }
        if (m <= 0) {
            return community;
        }
        boolean moved = true;
        for (int pass = 0; pass < MAX_PASSES && moved; pass++) {
            moved = false;
            for (int i = 0; i < n; i++) {
                int own = community[i];
                Map<Integer, Double> weightTo = new LinkedHashMap<>();
                for (Map.Entry<Integer, Double> edge : graph.adjacency.get(i).entrySet()) {
                    weightTo.merge(community[edge.getKey()], edge.getValue(), Double::sum);
                }
                communityTotal[own] -= degree[i];
                int best = own;
                double bestGain = gain(weightTo.getOrDefault(own, 0.0), communityTotal[own], degree[i], m, resolution);
                for (Map.Entry<Integer, Double> candidate : weightTo.entrySet()) {
                    int target = candidate.getKey();
                    if (target == own) {
                        continue;
                    }
                    double candidateGain = gain(candidate.getValue(), communityTotal[target], degree[i], m, resolution);
                    if (candidateGain > bestGain + EPSILON || (Math.abs(candidateGain - bestGain) <= EPSILON
                            && target < best)) {
                        bestGain = candidateGain;
                        best = target;
                    }
                }
                communityTotal[best] += degree[i];
                if (best != own) {
                    community[i] = best;
                    moved = true;
                }
            }
        }
        return community;
    }

    // 정점 i를 커뮤니티 c로 넣을 때의 모듈성 이득(상수 배 생략): k_i,in − γ · tot_c · k_i / 2m
    private static double gain(double weightIn, double communityTotal, double degree, double m, double resolution) {
        return weightIn - resolution * communityTotal * degree / (2 * m);
    }

    // Leiden식 정제 — 같은 커뮤니티 안에서 간선으로 이어진 성분만 묶는다 (끊어진 커뮤니티 금지). 결과는 최소 정점 순.
    private static List<List<Integer>> connectedComponents(Graph graph, int[] community) {
        int n = graph.size();
        boolean[] visited = new boolean[n];
        List<List<Integer>> components = new ArrayList<>();
        for (int start = 0; start < n; start++) {
            if (visited[start]) {
                continue;
            }
            List<Integer> component = new ArrayList<>();
            Deque<Integer> queue = new ArrayDeque<>();
            queue.add(start);
            visited[start] = true;
            while (!queue.isEmpty()) {
                int node = queue.poll();
                component.add(node);
                for (int neighbor : graph.adjacency.get(node).keySet()) {
                    if (!visited[neighbor] && community[neighbor] == community[node]) {
                        visited[neighbor] = true;
                        queue.add(neighbor);
                    }
                }
            }
            components.add(component.stream().sorted().toList());
        }
        return components;
    }

    // 커뮤니티를 정점 하나로 축소 — 커뮤니티 간 가중치 합을 간선으로, 내부 가중치 합을 self-loop로
    private static Graph aggregate(Graph graph, List<List<Integer>> groups) {
        int[] groupOf = new int[graph.size()];
        for (int g = 0; g < groups.size(); g++) {
            for (int node : groups.get(g)) {
                groupOf[node] = g;
            }
        }
        Graph next = new Graph(groups.size());
        Map<Long, Double> between = new LinkedHashMap<>();
        for (int i = 0; i < graph.size(); i++) {
            next.selfLoop[groupOf[i]] += graph.selfLoop[i];
            for (Map.Entry<Integer, Double> edge : graph.adjacency.get(i).entrySet()) {
                int j = edge.getKey();
                if (j < i) {
                    continue;
                }
                int gi = groupOf[i];
                int gj = groupOf[j];
                if (gi == gj) {
                    next.selfLoop[gi] += edge.getValue();
                } else {
                    long key = ((long) Math.min(gi, gj) << 32) | Math.max(gi, gj);
                    between.merge(key, edge.getValue(), Double::sum);
                }
            }
        }
        for (Map.Entry<Long, Double> entry : between.entrySet()) {
            int gi = (int) (entry.getKey() >> 32);
            int gj = (int) (entry.getKey() & 0xffffffffL);
            next.addEdge(gi, gj, entry.getValue());
        }
        return next;
    }
}
