package kr.moondeuk.api.review.generation.domain.sentence;

import java.util.List;

// 경계 판정 결과 + 관측값. segments는 [start, end) 0-base 청크 범위(정렬, 빠짐·겹침 없음).
// distances[i]는 청크 i와 i+1 사이 거리(1 − cos). initialCuts는 목표 크기 역산으로 고른 컷, finalCuts는 크기 보정 후 실제 컷.
// median/mad는 거리 분포 관측용(판정에 쓰지 않음 — 헤더 위치와 대조해 임베딩 변별력을 검증하는 재료).
// oversizedSegments는 max를 넘지만 청크 하나라 더 못 자른 세그먼트 인덱스.
public record BoundaryPlan(
        List<int[]> segments,
        double[] distances,
        List<Integer> initialCuts,
        List<Integer> finalCuts,
        double median,
        double mad,
        List<Integer> oversizedSegments
) {
}
