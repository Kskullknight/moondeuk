package kr.moondeuk.api.review.generation.application.dto;

// 생성 단위 하나 — [chunkStart, chunkEnd)는 0-base 청크 범위, allocationInput은 전역 배분에 보일 세그먼트 설명(요약 등).
// 세그먼트를 어떻게 만들었는지(Refine·Semantic·구조 분할)와 무관하게 배분·생성 꼬리는 이 형태만 본다.
public record SegmentSpec(int chunkStart, int chunkEnd, String allocationInput) {

    public SegmentSpec {
        if (chunkStart < 0 || chunkEnd <= chunkStart) {
            throw new IllegalArgumentException("세그먼트 범위가 잘못됨: [" + chunkStart + ", " + chunkEnd + ")");
        }
    }
}
