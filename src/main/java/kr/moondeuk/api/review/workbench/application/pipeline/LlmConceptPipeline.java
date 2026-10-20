package kr.moondeuk.api.review.workbench.application.pipeline;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import kr.moondeuk.api.review.generation.application.dto.LlmCallRecord;
import kr.moondeuk.api.review.generation.domain.TokenEstimator;
import kr.moondeuk.api.review.generation.infrastructure.ai.LlmClient;
import kr.moondeuk.api.review.generation.infrastructure.ai.LlmConcurrencyLimiter;
import kr.moondeuk.api.review.generation.infrastructure.ai.LlmSchemas;
import kr.moondeuk.api.review.generation.infrastructure.ai.splitter.chunk.Chunk;
import kr.moondeuk.api.review.workbench.application.concept.ConceptJson;
import kr.moondeuk.api.review.workbench.application.concept.ConceptJson.SegmentedConcept;
import kr.moondeuk.api.review.workbench.application.concept.ConceptJson.Segmentation;
import kr.moondeuk.api.review.workbench.application.concept.ConceptOptions;
import kr.moondeuk.api.review.workbench.application.concept.ConceptPromptProvider;
import kr.moondeuk.api.review.workbench.application.concept.ConceptQuizGenerator;
import kr.moondeuk.api.review.workbench.application.concept.ConceptQuizVerifier;
import kr.moondeuk.api.review.workbench.application.concept.ConceptResults;
import kr.moondeuk.api.review.generation.domain.sentence.ConceptPlan;
import kr.moondeuk.api.review.generation.domain.sentence.ConceptPlan.Concept;
import kr.moondeuk.api.review.generation.domain.sentence.ConceptPlan.ConceptGroup;
import kr.moondeuk.api.review.generation.domain.sentence.FragmentSplitter.Fragment;
import kr.moondeuk.api.review.workbench.domain.PipelineResult;
import lombok.extern.slf4j.Slf4j;

// 갈래 3 — LLM 개념 분할. 번호 붙인 조각 전문을 한 호출에 넣어 개념마다 근거 조각 번호를 함께 받는다. 분할·추출·연결이
// 한 번에 끝나고 임베딩을 쓰지 않는다. 응답은 검증한다: 범위 밖 번호는 버리고(invalidFragmentRefs), 근거 조각이 하나도
// 없는 개념은 생성할 원문이 없어 계획에서 빼고 ungroundedConcepts 에 남긴다.
// 생성 호출 단위: 조각을 공유하는 개념끼리 한 그룹(groupShared, 기본 true) — 같은 원문을 두 번 보내지 않고 "담당 개념 i·j"
// 지시로 한 호출. false 면 개념당 한 호출(원문 중복 전송, 비교용).
@Slf4j
@Component
public class LlmConceptPipeline implements QuizPipeline {

    static final String SCHEMA_NAME = "concept_segmentation";
    static final int MAX_OUTPUT_TOKENS = 8192;

    private final LlmClient llmClient;
    private final ConceptPromptProvider promptProvider;
    private final LlmConcurrencyLimiter limiter;
    private final ConceptQuizGenerator quizGenerator;
    private final ConceptQuizVerifier verifier;
    private final int maxInputTokens;
    private final ConceptJson json = new ConceptJson();

    public LlmConceptPipeline(LlmClient llmClient,
                              ConceptPromptProvider promptProvider,
                              LlmConcurrencyLimiter limiter,
                              ConceptQuizGenerator quizGenerator,
                              ConceptQuizVerifier verifier,
                              @Value("${app.review.generation.cluster.extract-max-input-tokens}") int maxInputTokens) {
        this.llmClient = llmClient;
        this.promptProvider = promptProvider;
        this.limiter = limiter;
        this.quizGenerator = quizGenerator;
        this.verifier = verifier;
        this.maxInputTokens = maxInputTokens;
    }

    @Override
    public String id() {
        return "llm-concept";
    }

    @Override
    public PipelineResult run(List<Chunk> chunks, PipelineContext context) {
        ConceptOptions options = ConceptOptions.from(context);
        boolean groupShared = context.boolOption("groupShared", true);
        List<Fragment> fragments = options.splitter().split(chunks);
        if (fragments.isEmpty()) {
            throw new IllegalStateException("조각이 없어 개념 분할을 할 수 없음");
        }
        String userPrompt = promptProvider.segmentationUserPrompt(fragments);
        int inputTokens = TokenEstimator.estimateTokens(userPrompt);
        if (inputTokens > maxInputTokens) {
            throw new IllegalStateException("개념 분할 입력이 토큰 마진 초과: " + inputTokens + " > " + maxInputTokens);
        }
        String conceptModel = context.conceptModel();
        long start = System.nanoTime();
        String response = limiter.run(() -> llmClient.completeStructured(conceptModel, promptProvider.jsonSystemPrompt(),
                userPrompt, SCHEMA_NAME, LlmSchemas.CONCEPT_SEGMENTATION_SCHEMA, MAX_OUTPUT_TOKENS));
        long durationMs = (System.nanoTime() - start) / 1_000_000;
        Segmentation segmentation = json.parseSegmentation(response);
        LlmCallRecord segmentCall = new LlmCallRecord("segment", null, conceptModel, inputTokens,
                TokenEstimator.estimateTokens(response), durationMs);

        Planned planned = plan(segmentation, fragments.size(), groupShared);
        log.info("LLM 개념 분할 완료 [fragments={}, concepts={}, ungrounded={}, groups={}, invalidRefs={}]",
                fragments.size(), planned.plan().concepts().size(), planned.ungrounded().size(),
                planned.plan().groups().size(), planned.invalidRefs().size());

        ConceptQuizGenerator.Generation generation = quizGenerator.generate(fragments, planned.plan(),
                options.generatedPerConcept(), context.generationModel(), options.quizPrompt());
        ConceptQuizVerifier.Verification verification = verifier.verify(planned.plan(), generation, options,
                context.verifyModel());

        Map<String, Object> extra = new LinkedHashMap<>();
        extra.put("groupShared", groupShared);
        extra.put("rawConceptCount", segmentation.concepts().size());
        extra.put("invalidFragmentRefs", planned.invalidRefs());
        extra.put("ungroundedConcepts", planned.ungrounded());
        return ConceptResults.build(fragments, planned.plan(), generation, verification, List.of(segmentCall),
                segmentation.learningGoal(), options.fragmentUnit(), options.quizzesPerConcept(), extra);
    }

    // 응답 → ConceptPlan. 조각 번호는 1-base → 0-base, 범위 밖·중복 정리. 그룹은 조각을 공유하는 개념의 연결 성분(union-find)
    static Planned plan(Segmentation segmentation, int fragmentCount, boolean groupShared) {
        List<Integer> invalidRefs = new ArrayList<>();
        List<Map<String, String>> ungrounded = new ArrayList<>();
        List<Concept> concepts = new ArrayList<>();
        List<List<Integer>> conceptFragments = new ArrayList<>();
        for (SegmentedConcept raw : segmentation.concepts()) {
            TreeSet<Integer> valid = new TreeSet<>();
            for (int ref : raw.fragments()) {
                if (ref < 1 || ref > fragmentCount) {
                    invalidRefs.add(ref);
                } else {
                    valid.add(ref - 1);
                }
            }
            if (valid.isEmpty()) {
                ungrounded.add(Map.of("name", raw.name(), "definition", raw.definition()));
                continue;
            }
            conceptFragments.add(List.copyOf(valid));
            // group 은 아래에서 정해지므로 임시 0 — 최종 레코드는 다시 만든다
            concepts.add(new Concept(concepts.size() + 1, raw.name(), raw.definition(), List.copyOf(valid), 0,
                    List.of()));
        }

        int n = concepts.size();
        int[] parent = new int[n];
        for (int i = 0; i < n; i++) {
            parent[i] = i;
        }
        if (groupShared) {
            Map<Integer, Integer> ownerByFragment = new LinkedHashMap<>();
            for (int i = 0; i < n; i++) {
                for (int fragment : conceptFragments.get(i)) {
                    Integer owner = ownerByFragment.putIfAbsent(fragment, i);
                    if (owner != null) {
                        union(parent, owner, i);
                    }
                }
            }
        }
        // 그룹 번호: 성분의 최소 조각 인덱스 순
        Map<Integer, TreeSet<Integer>> membersByRoot = new LinkedHashMap<>();
        for (int i = 0; i < n; i++) {
            membersByRoot.computeIfAbsent(find(parent, i), k -> new TreeSet<>()).add(i);
        }
        List<TreeSet<Integer>> components = new ArrayList<>(membersByRoot.values());
        components.sort((a, b) -> Integer.compare(minFragment(a, conceptFragments), minFragment(b, conceptFragments)));

        int[] groupOf = new int[n];
        List<ConceptGroup> groups = new ArrayList<>();
        for (TreeSet<Integer> component : components) {
            int groupIndex = groups.size() + 1;
            TreeSet<Integer> fragments = new TreeSet<>();
            List<Integer> conceptIndexes = new ArrayList<>();
            for (int member : component) {
                groupOf[member] = groupIndex;
                fragments.addAll(conceptFragments.get(member));
                conceptIndexes.add(member + 1);
            }
            groups.add(new ConceptGroup(groupIndex, List.copyOf(fragments), conceptIndexes));
        }
        List<Concept> finalConcepts = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            Concept c = concepts.get(i);
            finalConcepts.add(new Concept(c.index(), c.name(), c.definition(), c.fragments(), groupOf[i], List.of()));
        }
        return new Planned(new ConceptPlan(finalConcepts, groups), invalidRefs, ungrounded);
    }

    private static int minFragment(TreeSet<Integer> component, List<List<Integer>> conceptFragments) {
        return component.stream().mapToInt(i -> conceptFragments.get(i).get(0)).min().orElse(Integer.MAX_VALUE);
    }

    private static int find(int[] parent, int i) {
        while (parent[i] != i) {
            parent[i] = parent[parent[i]];
            i = parent[i];
        }
        return i;
    }

    private static void union(int[] parent, int a, int b) {
        int ra = find(parent, a);
        int rb = find(parent, b);
        if (ra != rb) {
            parent[Math.max(ra, rb)] = Math.min(ra, rb);
        }
    }

    record Planned(ConceptPlan plan, List<Integer> invalidRefs, List<Map<String, String>> ungrounded) {
    }
}
