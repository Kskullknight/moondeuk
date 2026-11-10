package kr.moondeuk.api.review.generation.domain.sentence;

import java.util.List;

import kr.moondeuk.api.review.generation.domain.sentence.FragmentSplitter.Fragment;

// 증분 판정이 확정해 내보낸 청크 하나(DEV-694). seq 는 문서 안 1-base 청크 번호, [start, end) 는 문서 전역 문장 범위,
// sentences 는 그 문장들(index = 전역 번호, chunkIndex = 도착 창 번호, pageLabel 유지). emittedAt 은 지금 모양으로 닫힌 창,
// availableAt 은 LLM 에 넘길 수 있게 된 창 — StreamingPlan 의 같은 이름 값과 같다.
public record EmittedSegment(int seq, int start, int end, List<Fragment> sentences, int chars, int emittedAt,
                             int availableAt) {

    public EmittedSegment {
        sentences = List.copyOf(sentences);
    }
}
