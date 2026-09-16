package kr.moondeuk.api.review.generation.domain.cluster;

import java.util.List;

// 클러스터링 결과 — 각 클러스터는 청크 인덱스(0-base) 오름차순, 클러스터 순서는 최소 인덱스 오름차순(문서 순서).
public record ClusterPlan(List<List<Integer>> clusters) {

    public ClusterPlan {
        clusters = clusters.stream().map(List::copyOf).toList();
    }

    public int size() {
        return clusters.size();
    }
}
