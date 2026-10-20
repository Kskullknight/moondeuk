package kr.moondeuk.api.review.workbench.application.pipeline;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;

import org.springframework.stereotype.Component;

import kr.moondeuk.api.review.generation.infrastructure.ai.EmbeddingClient;
import kr.moondeuk.api.review.generation.infrastructure.ai.splitter.chunk.Chunk;
import kr.moondeuk.api.review.workbench.application.concept.ConceptOptions;
import kr.moondeuk.api.review.workbench.application.concept.GroupedConceptRunner;
import kr.moondeuk.api.review.generation.domain.sentence.BoundaryPlan;
import kr.moondeuk.api.review.generation.domain.sentence.FragmentSplitter.Fragment;
import kr.moondeuk.api.review.workbench.domain.PipelineResult;
import kr.moondeuk.api.review.generation.domain.sentence.SegmentBoundaryDetector;
import kr.moondeuk.api.review.generation.domain.sentence.WindowDistances;
import lombok.extern.slf4j.Slf4j;

// 갈래 2 — 시멘틱 청킹으로 개념 형성. 조각(기본 단락)을 임베딩해 의미가 변하는 경계에서 끊어 순서를 지키는 구간을 만들고,
// 구간마다 개념을 뽑아 전역 병합한 뒤 담당 개념으로 생성한다. 기존 semantic 파이프라인과 다른 점: 입력이 청크가 아니라 조각,
// 세그먼트 목표가 10,000자가 아니라 개념 크기(1,500자), 경계 신호를 창 평균(window≥2, TextTiling)으로 안정화할 수 있다.
@Slf4j
@Component
public class SemanticConceptPipeline implements QuizPipeline {

    static final int DEFAULT_TARGET_CHARS = 1500;
    static final int DEFAULT_MAX_CHARS = 4000;
    static final int DEFAULT_MIN_CHARS = 300;

    private final EmbeddingClient embeddingClient;
    private final GroupedConceptRunner runner;

    public SemanticConceptPipeline(EmbeddingClient embeddingClient, GroupedConceptRunner runner) {
        this.embeddingClient = embeddingClient;
        this.runner = runner;
    }

    @Override
    public String id() {
        return "semantic-concept";
    }

    @Override
    public PipelineResult run(List<Chunk> chunks, PipelineContext context) {
        ConceptOptions options = ConceptOptions.from(context);
        int targetChars = context.intOption("targetChars", DEFAULT_TARGET_CHARS);
        int maxChars = context.intOption("maxChars", DEFAULT_MAX_CHARS);
        int minChars = context.intOption("minChars", DEFAULT_MIN_CHARS);
        int window = Math.max(1, context.intOption("window", 1));

        List<Fragment> fragments = options.splitter().split(chunks);
        if (fragments.isEmpty()) {
            throw new IllegalStateException("조각이 없어 경계를 판정할 수 없음");
        }
        List<float[]> embeddings = embeddingClient.embedAll(fragments.stream().map(Fragment::text).toList());
        List<Integer> chars = fragments.stream().map(Fragment::chars).toList();
        double[] distances = WindowDistances.compute(embeddings, window);
        BoundaryPlan plan = new SegmentBoundaryDetector(targetChars, maxChars, minChars)
                .detectWithDistances(chars, distances);
        List<List<Integer>> groupFragments = new ArrayList<>();
        for (int[] segment : plan.segments()) {
            groupFragments.add(IntStream.range(segment[0], segment[1]).boxed().toList());
        }
        log.info("시멘틱 개념 구간 [fragments={}, segments={}, window={}, target={}]", fragments.size(),
                groupFragments.size(), window, targetChars);

        Map<String, Object> extra = new LinkedHashMap<>();
        extra.put("distances", plan.distances());
        extra.put("initialCuts", plan.initialCuts());
        extra.put("finalCuts", plan.finalCuts());
        extra.put("median", plan.median());
        extra.put("mad", plan.mad());
        extra.put("oversizedSegments", plan.oversizedSegments());
        extra.put("window", window);
        extra.put("targetChars", targetChars);
        extra.put("maxChars", maxChars);
        extra.put("minChars", minChars);
        return runner.run(fragments, groupFragments, options, context, extra);
    }
}
