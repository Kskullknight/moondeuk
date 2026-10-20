package kr.moondeuk.api.review.workbench.application.pipeline;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.stereotype.Component;

import kr.moondeuk.api.review.generation.domain.cluster.AgglomerativeClusterer;
import kr.moondeuk.api.review.generation.domain.cluster.ClusterPlan;
import kr.moondeuk.api.review.generation.infrastructure.ai.EmbeddingClient;
import kr.moondeuk.api.review.generation.infrastructure.ai.splitter.chunk.Chunk;
import kr.moondeuk.api.review.workbench.application.concept.ConceptOptions;
import kr.moondeuk.api.review.workbench.application.concept.GroupedConceptRunner;
import kr.moondeuk.api.review.generation.domain.sentence.FragmentSplitter.Fragment;
import kr.moondeuk.api.review.workbench.domain.PipelineResult;
import lombok.extern.slf4j.Slf4j;

// 갈래 1 — 클러스터링으로 개념 형성. 조각(기본 단락)을 임베딩해 비슷한 것끼리 순서 무관하게 k 묶음으로 모으고, 묶음마다
// 개념을 뽑아 전역 병합한 뒤 담당 개념으로 생성한다. 기존 cluster 파이프라인과 다른 점: 입력이 청크가 아니라 조각이라
// k 가 청크 수−1 에 묶이지 않고, k 를 개념 크기(target 글자 수)·급증점(dendrogram)·고정값으로 정하며, 개념 목록은
// 전체가 아니라 묶음 안에서 뽑아 연결이 구조적으로 맞는다.
@Slf4j
@Component
public class ClusterConceptPipeline implements QuizPipeline {

    static final int DEFAULT_TARGET_CHARS = 1500;

    private final EmbeddingClient embeddingClient;
    private final GroupedConceptRunner runner;

    public ClusterConceptPipeline(EmbeddingClient embeddingClient, GroupedConceptRunner runner) {
        this.embeddingClient = embeddingClient;
        this.runner = runner;
    }

    @Override
    public String id() {
        return "cluster-concept";
    }

    @Override
    public PipelineResult run(List<Chunk> chunks, PipelineContext context) {
        ConceptOptions options = ConceptOptions.from(context);
        String kMethod = context.stringOption("kMethod", "target");
        int targetChars = context.intOption("targetChars", DEFAULT_TARGET_CHARS);

        List<Fragment> fragments = options.splitter().split(chunks);
        if (fragments.isEmpty()) {
            throw new IllegalStateException("조각이 없어 클러스터링을 할 수 없음");
        }
        List<float[]> embeddings = embeddingClient.embedAll(fragments.stream().map(Fragment::text).toList());
        int cap = Math.max(1, fragments.size() - 1);
        double[] mergeDistances = fragments.size() >= 2 ? AgglomerativeClusterer.mergeDistances(embeddings) : new double[0];
        KChoice k = chooseK(kMethod, fragments, mergeDistances, cap, targetChars, context);
        ClusterPlan plan = AgglomerativeClusterer.cluster(embeddings, k.value());
        log.info("클러스터 개념 구간 [fragments={}, k={}({}), clusters={}]", fragments.size(), k.value(), k.source(),
                plan.size());

        Map<String, Object> extra = new LinkedHashMap<>();
        extra.put("kMethod", kMethod);
        extra.put("k", k.value());
        extra.put("kSource", k.source());
        extra.put("targetChars", targetChars);
        extra.put("mergeDistances", mergeDistances);
        extra.put("clusters", plan.clusters());
        return runner.run(fragments, plan.clusters(), options, context, extra);
    }

    // target: k = ceil(총 글자 / targetChars) / dendrogram: 병합 거리 급증점 / fixed: 옵션 k. 전부 [1, 조각 수−1] 로 자른다
    static KChoice chooseK(String kMethod, List<Fragment> fragments, double[] mergeDistances, int cap, int targetChars,
                           PipelineContext context) {
        int k;
        switch (kMethod) {
            case "target" -> {
                int totalChars = fragments.stream().mapToInt(Fragment::chars).sum();
                k = (int) Math.ceil(totalChars / (double) Math.max(1, targetChars));
            }
            case "dendrogram" -> k = fragments.size() < 3 ? 1 : AgglomerativeClusterer.suggestK(mergeDistances, 2, cap);
            case "fixed" -> k = context.intOption("k", 1);
            default -> throw new IllegalArgumentException("kMethod 는 target, dendrogram, fixed 중 하나: " + kMethod);
        }
        return new KChoice(Math.max(1, Math.min(cap, k)), kMethod);
    }

    record KChoice(int value, String source) {
    }
}
