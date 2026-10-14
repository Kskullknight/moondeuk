package kr.moondeuk.api.review.workbench.application.concept;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.stream.Collectors;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.core.task.TaskExecutor;
import org.springframework.stereotype.Component;

import kr.moondeuk.api.review.generation.application.dto.ConceptExtraction;
import kr.moondeuk.api.review.generation.application.dto.LlmCallRecord;
import kr.moondeuk.api.review.generation.domain.TokenEstimator;
import kr.moondeuk.api.review.generation.infrastructure.ai.LlmClient;
import kr.moondeuk.api.review.generation.infrastructure.ai.LlmConcurrencyLimiter;
import kr.moondeuk.api.review.workbench.application.concept.ConceptPromptProvider.CandidateConcept;
import kr.moondeuk.api.review.workbench.domain.FragmentSplitter.Fragment;
import lombok.extern.slf4j.Slf4j;

// 구간별 개념 추출(클러스터링·시멘틱 갈래) — 구간(조각 묶음)마다 기존 개념 추출 호출(CONCEPT_SCHEMA)을 병렬로 돌려
// 병합 전 후보 개념을 모은다. 구간 안에서 뽑으니 개념의 근거 조각은 그 구간으로 자동 연결된다 — 연결 단계가 없는 대신
// 구간을 넘는 중복은 ConceptMerger 가 전역에서 정리한다. 호출은 SegmentSummarizer 와 같은 팬아웃 패턴(가상 스레드 + 리미터).
@Slf4j
@Component
public class GroupConceptExtractor {

    private final LlmClient llmClient;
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
            for (String line : result.extraction().concepts()) {
                String[] parts = ConceptJson.splitNameDefinition(line);
                if (parts[0].isBlank()) {
                    continue;
                }
                candidates.add(new CandidateConcept(candidates.size() + 1, parts[0], parts[1], result.group()));
            }
            goals.add(result.extraction().learningGoal());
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
        long start = System.nanoTime();
        ConceptExtraction extraction = llmClient.extractConcepts(modelId, promptProvider.jsonSystemPrompt(), userPrompt);
        long durationMs = (System.nanoTime() - start) / 1_000_000;
        return new GroupResult(group, extraction, new LlmCallRecord("extract", group, modelId,
                TokenEstimator.estimateTokens(userPrompt),
                TokenEstimator.estimateTokens(extraction.learningGoal() + String.join("", extraction.concepts())),
                durationMs));
    }

    private record GroupResult(int group, ConceptExtraction extraction, LlmCallRecord call) {
    }
}
