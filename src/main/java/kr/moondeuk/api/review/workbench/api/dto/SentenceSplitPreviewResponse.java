package kr.moondeuk.api.review.workbench.api.dto;

import java.util.List;
import java.util.Set;
import java.util.stream.IntStream;

import kr.moondeuk.api.review.generation.application.sentence.SentenceChunkOptions;
import kr.moondeuk.api.review.generation.application.sentence.SentenceChunking;
import kr.moondeuk.api.review.workbench.application.sentence.SentenceSplitPreview;
import kr.moondeuk.api.review.generation.domain.sentence.FragmentSplitter.Fragment;

// 문장 청킹 추적 응답 — 문장(원본 청크·페이지·다음 경계 거리·컷 여부) → 거리·임계·컷 → 청크(문장 범위·원본 청크·전문) 순으로
// 한 경계가 왜 컷이 됐는지 따라갈 수 있게 평탄화한다. distances[i] 는 문장 i|i+1 경계, cut 은 그 경계가 최종 컷인지.
public record SentenceSplitPreviewResponse(
        String fileType,
        String transcribeModelId,
        int sourceChunkCount,
        int sentenceCount,
        int chunkCount,
        double percentile,
        double threshold,
        int window,
        int maxChars,
        int minChars,
        int minFragmentChars,
        double median,
        double mad,
        double[] distances,
        List<Integer> initialCuts,
        List<Integer> finalCuts,
        List<Integer> oversizedSegments,
        List<SentenceView> sentences,
        List<ChunkView> chunks
) {

    // distanceToNext·cut 은 마지막 문장에서 null
    public record SentenceView(int index, int sourceChunk, String page, int chars, String text, Double distanceToNext,
                               Boolean cut) {
    }

    public record ChunkView(int index, int sentenceStart, int sentenceEnd, int chars, List<Integer> sourceChunks,
                            String text) {
    }

    public static SentenceSplitPreviewResponse from(SentenceSplitPreview preview) {
        SentenceChunking chunking = preview.chunking();
        SentenceChunkOptions options = chunking.options();
        List<Fragment> sentences = chunking.sentences();
        double[] distances = chunking.distances();
        Set<Integer> cuts = Set.copyOf(chunking.plan().finalCuts());
        List<SentenceView> sentenceViews = IntStream.range(0, sentences.size()).mapToObj(i -> {
            Fragment s = sentences.get(i);
            boolean last = i == sentences.size() - 1;
            return new SentenceView(s.index(), s.chunkIndex(), s.pageLabel(), s.chars(), s.text(),
                    last ? null : distances[i], last ? null : cuts.contains(i));
        }).toList();
        List<ChunkView> chunkViews = chunking.chunks().stream()
                .map(c -> new ChunkView(c.index(), c.sentenceStart(), c.sentenceEnd(), c.chars(), c.sourceChunks(), c.text()))
                .toList();
        return new SentenceSplitPreviewResponse(preview.fileType().name(), preview.transcribeModelId(),
                preview.sourceChunkCount(), sentences.size(), chunkViews.size(), options.percentile(),
                chunking.threshold(), options.window(), options.maxChars(), options.minChars(),
                options.minFragmentChars(), chunking.plan().median(), chunking.plan().mad(), distances,
                chunking.plan().initialCuts(), chunking.plan().finalCuts(), chunking.plan().oversizedSegments(),
                sentenceViews, chunkViews);
    }
}
