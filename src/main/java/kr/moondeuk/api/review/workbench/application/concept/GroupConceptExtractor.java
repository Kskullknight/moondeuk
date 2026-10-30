package kr.moondeuk.api.review.workbench.application.concept;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.stream.Collectors;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.core.task.TaskExecutor;
import org.springframework.stereotype.Component;

import kr.moondeuk.api.review.generation.application.dto.LlmCallRecord;
import kr.moondeuk.api.review.generation.domain.TokenEstimator;
import kr.moondeuk.api.review.generation.exception.QuizJsonParseException;
import kr.moondeuk.api.review.generation.infrastructure.ai.LlmClient;
import kr.moondeuk.api.review.generation.infrastructure.ai.LlmConcurrencyLimiter;
import kr.moondeuk.api.review.generation.infrastructure.ai.LlmSchemas;
import kr.moondeuk.api.review.workbench.application.concept.ConceptJson.ConceptNode;
import kr.moondeuk.api.review.workbench.application.concept.ConceptPromptProvider.CandidateConcept;
import kr.moondeuk.api.review.generation.domain.sentence.FragmentSplitter.Fragment;
import lombok.extern.slf4j.Slf4j;

// 구간별 개념 추출(클러스터링·시멘틱 갈래) — 구간(조각 묶음)마다 지식 노드 추출 호출(CONCEPT_NODE_SCHEMA)을 병렬로 돌려
// 병합 전 후보 개념을 모은다. 노드 제목이 개념명, 요약·메커니즘·트레이드오프를 합친 문장이 정의가 된다(ConceptNode.definition).
// 구간 안에서 뽑으니 개념의 근거 조각은 그 구간으로 자동 연결된다 — 연결 단계가 없는 대신 구간을 넘는 중복은 ConceptMerger 가
// 전역에서 정리한다. 호출은 SegmentSummarizer 와 같은 팬아웃 패턴(가상 스레드 + 리미터). 한 구간의 응답 파싱 실패는 그 구간만
// 빈 결과로 둔다(생성 단계와 같은 방침). 지식 노드 지시문에는 학습 목표가 없어 구간별 goals 는 빈 문자열이다.
@Slf4j
@Component
public class GroupConceptExtractor {

    static final String SCHEMA_NAME = "concept_nodes";
    // 노드 하나 ≈ 요약 2~3문장 + 메커니즘·트레이드오프 각 몇 항목 ≈ 400 토큰, 상한(maxPerGroup) 보다 넉넉하게
    static final int OUTPUT_TOKENS_BASE = 1024;
    static final int OUTPUT_TOKENS_PER_NODE = 600;

    private final LlmClient llmClient;
    private final ConceptJson json = new ConceptJson();
    private final ConceptPromptProvider promptProvider;
    private final TaskExecutor executor;
    private final LlmConcurrencyLimiter limiter;

    public GroupConceptExtractor(LlmClient llmClient,
                                 ConceptPromptProvider promptProvider,
                                 @Qualifier("virtualTaskExecutor") TaskExecutor executor,
                                 LlmConcurrencyLimiter limiter) {
        this.llmClient = llmClient;
        this.promptProvider = promptProvider;
        this.executor = executor;
        this.limiter = limiter;
    }

    // candidates 는 구간 순·응답 순으로 1-base 번호. goals 는 구간별 한 줄 주제(구간 수와 같은 길이, 빈 구간은 "")
    public record Extraction(List<CandidateConcept> candidates, List<String> goals, List<LlmCallRecord> calls) {
    }

    // groupFragments: 구간마다 조각 인덱스(0-base) 목록, 구간 번호는 목록 위치 + 1
    public Extraction extractAll(List<Fragment> fragments, List<List<Integer>> groupFragments, String modelId,
                                 int maxPerGroup) {
        List<CompletableFuture<GroupResult>> futures = new ArrayList<>();
        for (int g = 0; g < groupFragments.size(); g++) {
            int group = g + 1;
            String document = joinFragments(fragments, groupFragments.get(g));
            futures.add(CompletableFuture.supplyAsync(
                    () -> limiter.run(() -> extractOne(group, document, modelId, maxPerGroup)), executor));
        }
        List<GroupResult> results;
        try {
            results = futures.stream().map(CompletableFuture::join).toList();
        } catch (CompletionException e) {
            if (e.getCause() instanceof RuntimeException cause) {
                throw cause;
            }
            throw e;
        }
        List<CandidateConcept> candidates = new ArrayList<>();
        List<String> goals = new ArrayList<>();
        List<LlmCallRecord> calls = new ArrayList<>();
        for (GroupResult result : results) {
            for (ConceptNode node : result.nodes()) {
                candidates.add(new CandidateConcept(candidates.size() + 1, node.title(), node.definition(),
                        result.group()));
            }
            goals.add("");
            calls.add(result.call());
        }
        log.info("구간별 개념 추출 완료 [groups={}, candidates={}, model={}]", groupFragments.size(), candidates.size(),
                modelId);
        return new Extraction(List.copyOf(candidates), List.copyOf(goals), List.copyOf(calls));
    }

    static String joinFragments(List<Fragment> fragments, List<Integer> indexes) {
        return indexes.stream().sorted().map(i -> fragments.get(i).text()).collect(Collectors.joining("\n\n"));
    }

    private GroupResult extractOne(int group, String document, String modelId, int maxPerGroup) {
        String userPrompt = promptProvider.groupExtractUserPrompt(document, maxPerGroup);
        int maxOutput = OUTPUT_TOKENS_BASE + OUTPUT_TOKENS_PER_NODE * Math.max(1, maxPerGroup);
        long start = System.nanoTime();
        String response = "";
        List<ConceptNode> nodes = List.of();
        try {
            response = llmClient.completeStructured(modelId, promptProvider.nodeExtractSystemPrompt(), userPrompt,
                    SCHEMA_NAME, LlmSchemas.CONCEPT_NODE_SCHEMA, maxOutput);
            nodes = json.parseNodes(response);
        } catch (QuizJsonParseException e) {
            log.warn("지식 노드 추출 응답 파싱 실패 — 구간을 빈 결과로 둠 [group={}]", group, e);
        }
        long durationMs = (System.nanoTime() - start) / 1_000_000;
        return new GroupResult(group, nodes, new LlmCallRecord("extract", group, modelId,
                TokenEstimator.estimateTokens(userPrompt), TokenEstimator.estimateTokens(response), durationMs));
    }

    private record GroupResult(int group, List<ConceptNode> nodes, LlmCallRecord call) {
    }
}
