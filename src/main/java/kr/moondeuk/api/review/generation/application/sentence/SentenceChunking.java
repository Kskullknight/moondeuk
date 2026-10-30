package kr.moondeuk.api.review.generation.application.sentence;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import kr.moondeuk.api.review.generation.domain.sentence.BoundaryPlan;
import kr.moondeuk.api.review.generation.domain.sentence.FragmentSplitter.Fragment;

// 문장 청킹 결과 — 추적에 필요한 중간 산출물(문장·거리·임계·컷)과 최종 청크를 함께 든다.
// sentences 는 문서 순 0-base, distances[i] 는 문장 i|i+1 경계의 거리, chunks 는 1-base index 의 연속 문장 범위.
public record SentenceChunking(
        List<Fragment> sentences,
        double[] distances,
        double threshold,
        BoundaryPlan plan,
        List<SentenceChunk> chunks,
        SentenceChunkOptions options
) {

    // sourceChunks: 이 청크의 문장들이 속한 원본 청크 인덱스(정렬·중복 없음) — 워크벤치 타임라인·출처 투영의 근거
    public record SentenceChunk(int index, int sentenceStart, int sentenceEnd, int chars, List<Integer> sourceChunks,
                                String text) {
    }

    // 워크벤치 결과 메타 — UI 거리 패널 계약(distances·finalCuts·window·median·mad·oversizedSegments)에 임계·문장 수를 더한다
    public Map<String, Object> meta() {
        Map<String, Object> meta = new LinkedHashMap<>();
        meta.put("distances", plan.distances());
        meta.put("threshold", threshold);
        meta.put("percentile", options.percentile());
        meta.put("initialCuts", plan.initialCuts());
        meta.put("finalCuts", plan.finalCuts());
        meta.put("median", plan.median());
        meta.put("mad", plan.mad());
        meta.put("oversizedSegments", plan.oversizedSegments());
        meta.put("sentenceCount", sentences.size());
        meta.put("segmentChars", chunks.stream().map(SentenceChunk::chars).toList());
        meta.put("window", options.window());
        meta.put("maxChars", options.maxChars());
        meta.put("minChars", options.minChars());
        meta.put("minFragmentChars", options.minFragmentChars());
        return meta;
    }
}
