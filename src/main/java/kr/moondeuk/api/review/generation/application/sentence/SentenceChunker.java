package kr.moondeuk.api.review.generation.application.sentence;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import org.springframework.stereotype.Component;

import kr.moondeuk.api.review.generation.infrastructure.ai.EmbeddingClient;
import kr.moondeuk.api.review.generation.infrastructure.ai.splitter.chunk.Chunk;
import kr.moondeuk.api.review.generation.application.sentence.SentenceChunking.SentenceChunk;
import kr.moondeuk.api.review.generation.domain.sentence.BoundaryPlan;
import kr.moondeuk.api.review.generation.domain.sentence.ConceptPlan;
import kr.moondeuk.api.review.generation.domain.sentence.FragmentSplitter;
import kr.moondeuk.api.review.generation.domain.sentence.FragmentSplitter.Fragment;
import kr.moondeuk.api.review.generation.domain.sentence.FragmentSplitter.Unit;
import kr.moondeuk.api.review.generation.domain.sentence.SegmentBoundaryDetector;
import kr.moondeuk.api.review.generation.domain.sentence.WindowDistances;
import lombok.extern.slf4j.Slf4j;

// 문장 청킹(semantic chunking) — 원본 청크(md 섹션·전사 페이지 창)를 문장까지 다시 자르고 문장마다 임베딩해,
// 인접 문장 거리(1−cos)가 백분위 임계를 넘는 곳을 청크 경계로 삼는다. LLM 호출 없음, 결정적.
// 파이프라인(생성)과 미리보기 API(추적)가 이 한 곳을 공유해 보이는 청크와 생성에 쓰인 청크가 같다.
@Slf4j
@Component
public class SentenceChunker {

    // 문장을 청크로 이을 때의 구분자 — 단락을 꾸며내지 않도록 빈 줄이 아니라 줄바꿈
    static final String SENTENCE_JOIN = "\n";

    private final EmbeddingClient embeddingClient;

    public SentenceChunker(EmbeddingClient embeddingClient) {
        this.embeddingClient = embeddingClient;
    }

    public SentenceChunking chunk(List<Chunk> chunks, SentenceChunkOptions options) {
        List<Fragment> sentences = new FragmentSplitter(Unit.SENTENCE, options.minFragmentChars()).split(chunks);
        if (sentences.isEmpty()) {
            throw new IllegalStateException("문장이 없어 경계를 판정할 수 없음");
        }
        List<float[]> embeddings = embeddingClient.embedAll(sentences.stream().map(Fragment::text).toList());
        double[] distances = WindowDistances.compute(embeddings, options.window());
        double threshold = SegmentBoundaryDetector.percentile(distances, options.percentile());
        BoundaryPlan plan = SegmentBoundaryDetector.byPercentile(options.percentile(), options.maxChars(), options.minChars())
                .detectWithDistances(sentences.stream().map(Fragment::chars).toList(), distances);

        List<SentenceChunk> result = new ArrayList<>(plan.segments().size());
        for (int[] segment : plan.segments()) {
            List<Integer> range = IntStream.range(segment[0], segment[1]).boxed().toList();
            String text = range.stream().map(i -> sentences.get(i).text()).collect(Collectors.joining(SENTENCE_JOIN));
            result.add(new SentenceChunk(result.size() + 1, segment[0], segment[1], text.length(),
                    ConceptPlan.chunksOf(range, sentences), text));
        }
        log.info("문장 청킹 [sentences={}, chunks={}, percentile={}, threshold={}, window={}]", sentences.size(),
                result.size(), options.percentile(), threshold, options.window());
        return new SentenceChunking(sentences, distances, threshold, plan, List.copyOf(result), options);
    }
}
