package kr.moondeuk.api.review.generation.domain.sentence;

import java.util.List;

// 스트리밍 경계 판정 결과(DEV-693). segments 는 [start, end) 0-base 문장 범위(정렬, 빠짐·겹침 없음).
// tauCuts 는 고정 임계 초과로 닫은 경계, maxCuts 는 누적 max 초과로 끊은 경계(둘 다 병합으로 사라진 것 포함),
// tauCutDecidedAt/maxCutDecidedAt 은 같은 순서의 컷이 결정된 문장 인덱스 — 그 문장이 도착한 순간 잘랐다(max 컷은 보통 경계보다 뒤).
// mergedCuts 는 min 병합으로 사라진 경계, finalCuts 는 segments 사이의 실제 경계.
// emittedAt[k] 는 세그먼트 k 가 지금 모양으로 닫힌 창(마지막 방출·병합이 일어난 창), availableAt[k] 는 LLM 에 넘길 수 있는 도착 창 —
// 다음 세그먼트가 방출된 창(마지막은 문서 끝 창). emittedAt ≤ availableAt.
// oversizedSegments 는 max 를 넘지만 문장 하나라 더 못 자른 세그먼트 인덱스.
public record StreamingPlan(
        List<int[]> segments,
        List<Integer> tauCuts,
        List<Integer> tauCutDecidedAt,
        List<Integer> maxCuts,
        List<Integer> maxCutDecidedAt,
        List<Integer> mergedCuts,
        List<Integer> finalCuts,
        List<Integer> emittedAt,
        List<Integer> availableAt,
        List<Integer> oversizedSegments
) {
}
