package kr.moondeuk.api.review.workbench.application.concept;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

import org.springframework.stereotype.Component;

import kr.moondeuk.api.review.generation.application.dto.LlmCallRecord;
import kr.moondeuk.api.review.generation.domain.TokenEstimator;
import kr.moondeuk.api.review.generation.infrastructure.ai.LlmClient;
import kr.moondeuk.api.review.generation.infrastructure.ai.LlmConcurrencyLimiter;
import kr.moondeuk.api.review.generation.infrastructure.ai.LlmSchemas;
import kr.moondeuk.api.review.workbench.application.concept.ConceptJson.MergeGroup;
import kr.moondeuk.api.review.workbench.application.concept.ConceptPromptProvider.CandidateConcept;
import kr.moondeuk.api.review.generation.domain.sentence.ConceptPlan;
import kr.moondeuk.api.review.generation.domain.sentence.ConceptPlan.Concept;
import kr.moondeuk.api.review.generation.domain.sentence.ConceptPlan.ConceptGroup;
import lombok.extern.slf4j.Slf4j;

// 전역 개념 병합(클러스터링·시멘틱 갈래) — 구간별로 뽑은 후보를 한 호출(CONCEPT_MERGE_SCHEMA)에 넣어 같은 개념끼리 묶고
// 최종 ConceptPlan 을 만든다. 응답은 검증해서 쓴다: 범위 밖 번호는 무시, 두 묶음에 든 번호는 먼저 나온 묶음이 갖고,
// 어느 묶음에도 없는 후보는 홀로 개념이 된다. 최종 개념 순서는 첫 후보 번호(문서 순) 오름차순.
// 병합된 개념이 여러 구간에 걸치면 조각은 합집합, 생성을 맡는 대표 구간은 후보 수가 가장 많은 구간(동률은 앞 구간).
@Slf4j
@Component
public class ConceptMerger {

    static final String SCHEMA_NAME = "concept_merge";
    // 후보 30개 × 이름·정의 ≈ 3k 토큰 — 넉넉히
    static final int MAX_OUTPUT_TOKENS = 8192;

    private final LlmClient llmClient;
    private final ConceptPromptProvider promptProvider;
    private final LlmConcurrencyLimiter limiter;
    private final ConceptJson json = new ConceptJson();

    public ConceptMerger(LlmClient llmClient, ConceptPromptProvider promptProvider, LlmConcurrencyLimiter limiter) {
        this.llmClient = llmClient;
        this.promptProvider = promptProvider;
        this.limiter = limiter;
    }

    // call 은 후보가 2개 미만이라 호출을 건너뛰었으면 null. ignoredMembers: 범위 밖·중복으로 무시한 응답 번호(관측용)
    public record Merged(ConceptPlan plan, List<MergeGroup> rawGroups, LlmCallRecord call, List<Integer> ignoredMembers) {
    }

    public Merged merge(List<CandidateConcept> candidates, List<List<Integer>> groupFragments, String modelId) {
        List<MergeGroup> rawGroups = List.of();
        LlmCallRecord call = null;
        if (candidates.size() >= 2) {
            String userPrompt = promptProvider.mergeUserPrompt(candidates);
            long start = System.nanoTime();
            String response = limiter.run(() -> llmClient.completeStructured(modelId, promptProvider.jsonSystemPrompt(),
                    userPrompt, SCHEMA_NAME, LlmSchemas.CONCEPT_MERGE_SCHEMA, MAX_OUTPUT_TOKENS));
            long durationMs = (System.nanoTime() - start) / 1_000_000;
            rawGroups = json.parseMerge(response);
            call = new LlmCallRecord("merge", null, modelId, TokenEstimator.estimateTokens(userPrompt),
                    TokenEstimator.estimateTokens(response), durationMs);
        }
        List<Integer> ignored = new ArrayList<>();
        List<Bucket> buckets = buckets(candidates, rawGroups, ignored);
        ConceptPlan plan = toPlan(candidates, buckets, groupFragments);
        log.info("개념 병합 완료 [candidates={}, concepts={}, merged={}, ignored={}]", candidates.size(),
                plan.concepts().size(), plan.concepts().stream().filter(c -> !c.mergedFrom().isEmpty()).count(),
                ignored.size());
        return new Merged(plan, rawGroups, call, List.copyOf(ignored));
    }

    // 응답 묶음을 검증해 후보 번호 묶음으로 — 빠진 후보는 홀로 묶음, 전체를 첫 번호 순으로 정렬
    private static List<Bucket> buckets(List<CandidateConcept> candidates, List<MergeGroup> rawGroups,
                                        List<Integer> ignored) {
        Set<Integer> taken = new HashSet<>();
        List<Bucket> buckets = new ArrayList<>();
        for (MergeGroup raw : rawGroups) {
            TreeSet<Integer> members = new TreeSet<>();
            for (int member : raw.members()) {
                if (member < 1 || member > candidates.size() || !taken.add(member)) {
                    ignored.add(member);
                    continue;
                }
                members.add(member);
            }
            if (!members.isEmpty()) {
                buckets.add(new Bucket(List.copyOf(members), raw.name(), raw.definition()));
            }
        }
        for (CandidateConcept candidate : candidates) {
            if (!taken.contains(candidate.index())) {
                buckets.add(new Bucket(List.of(candidate.index()), candidate.name(), candidate.definition()));
            }
        }
        buckets.sort(Comparator.comparingInt(bucket -> bucket.members().get(0)));
        return buckets;
    }

    private static ConceptPlan toPlan(List<CandidateConcept> candidates, List<Bucket> buckets,
                                      List<List<Integer>> groupFragments) {
        List<Concept> concepts = new ArrayList<>();
        Map<Integer, List<Integer>> conceptsByGroup = new LinkedHashMap<>();
        for (int g = 1; g <= groupFragments.size(); g++) {
            conceptsByGroup.put(g, new ArrayList<>());
        }
        for (Bucket bucket : buckets) {
            List<CandidateConcept> members = bucket.members().stream().map(i -> candidates.get(i - 1)).toList();
            CandidateConcept first = members.get(0);
            String name = bucket.name().isBlank() ? first.name() : bucket.name();
            String definition = bucket.definition().isBlank() ? first.definition() : bucket.definition();
            int representative = representativeGroup(members);
            TreeSet<Integer> fragments = new TreeSet<>();
            for (CandidateConcept member : members) {
                fragments.addAll(groupFragments.get(member.group() - 1));
            }
            int index = concepts.size() + 1;
            concepts.add(new Concept(index, name, definition, List.copyOf(fragments), representative,
                    members.size() > 1 ? bucket.members() : List.of()));
            conceptsByGroup.get(representative).add(index);
        }
        List<ConceptGroup> groups = new ArrayList<>();
        for (int g = 1; g <= groupFragments.size(); g++) {
            groups.add(new ConceptGroup(g, groupFragments.get(g - 1), conceptsByGroup.get(g)));
        }
        return new ConceptPlan(concepts, groups);
    }

    // 후보가 가장 많은 구간, 동률은 앞 구간
    private static int representativeGroup(List<CandidateConcept> members) {
        Map<Integer, Integer> counts = new LinkedHashMap<>();
        for (CandidateConcept member : members) {
            counts.merge(member.group(), 1, Integer::sum);
        }
        return counts.entrySet().stream()
                .min(Comparator.<Map.Entry<Integer, Integer>>comparingInt(e -> -e.getValue())
                        .thenComparingInt(Map.Entry::getKey))
                .orElseThrow()
                .getKey();
    }

    private record Bucket(List<Integer> members, String name, String definition) {
    }
}
