package kr.moondeuk.api.review.workbench.application.concept;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.task.TaskExecutor;
import org.springframework.stereotype.Component;

import kr.moondeuk.api.review.generation.application.dto.LlmCallRecord;
import kr.moondeuk.api.review.generation.domain.RefusalQuizPolicy;
import kr.moondeuk.api.review.generation.domain.TokenEstimator;
import kr.moondeuk.api.review.generation.exception.QuizJsonParseException;
import kr.moondeuk.api.review.generation.infrastructure.ai.LlmClient;
import kr.moondeuk.api.review.generation.infrastructure.ai.LlmConcurrencyLimiter;
import kr.moondeuk.api.review.generation.infrastructure.ai.LlmSchemas;
import kr.moondeuk.api.review.quiz.domain.QuizCommand;
import kr.moondeuk.api.review.generation.application.staged.StagedJson.ConceptQuiz;
import kr.moondeuk.api.review.generation.domain.sentence.ConceptPlan;
import kr.moondeuk.api.review.generation.domain.sentence.ConceptPlan.Concept;
import kr.moondeuk.api.review.generation.domain.sentence.ConceptPlan.ConceptGroup;
import kr.moondeuk.api.review.generation.domain.sentence.ConceptPlan.LinkError;
import kr.moondeuk.api.review.generation.domain.sentence.FragmentSplitter.Fragment;
import lombok.extern.slf4j.Slf4j;

// 담당 개념 생성 — 그룹(조각 묶음)마다 그 그룹의 개념 목록과 "개념당 정확히 N개" 지시를 붙여 한 번 호출하고, 문항마다
// 돌아온 conceptIndex 를 ConceptPlan 으로 검증한다(그룹 밖·없는 번호·누락은 linkError 로 남기되 문항은 버리지 않는다 —
// 연결 오류가 1순위 지표라 관측해야 한다). 개념당 N 을 넘는 문항도 버리지 않고 overflow 로 표시한다(2단계 과생성 관측).
// 그룹 원문이 호출 토큰 마진을 넘으면 개념 단위로 쪼개 그 개념의 조각만 보낸다. 세 갈래가 모두 이 꼬리를 쓴다.
// 정제 규칙은 운영 sanitize 와 같다(거절 문항 드롭, 4지·정답 1개). 응답 파싱 실패는 그 호출만 빈 결과로 기록한다.
@Slf4j
@Component
public class ConceptQuizGenerator {

    static final String SCHEMA_NAME = "quizzes_with_concept";
    static final int CHOICE_COUNT = 4;
    // 문항 하나 ≈ 150 토큰, 개념 × N 문항에 여유. 상한 16k — OpenAI·Bedrock 양쪽에서 안전한 값
    static final int OUTPUT_TOKENS_PER_QUIZ = 400;
    static final int OUTPUT_TOKENS_BASE = 1024;
    static final int OUTPUT_TOKENS_CAP = 16384;

    private final LlmClient llmClient;
    private final ConceptPromptProvider promptProvider;
    private final TaskExecutor executor;
    private final LlmConcurrencyLimiter limiter;
    private final int maxInputTokens;
    private final ConceptJson json = new ConceptJson();

    public ConceptQuizGenerator(LlmClient llmClient,
                                ConceptPromptProvider promptProvider,
                                @Qualifier("virtualTaskExecutor") TaskExecutor executor,
                                LlmConcurrencyLimiter limiter,
                                @Value("${stacked.max-input-tokens:100000}") int maxInputTokens) {
        this.llmClient = llmClient;
        this.promptProvider = promptProvider;
        this.executor = executor;
        this.limiter = limiter;
        this.maxInputTokens = maxInputTokens;
    }

    // 문항 하나 — group 은 호출을 맡은 그룹, linkError 는 정상이면 null, overflow 는 개념당 N 을 넘어 나온 문항,
    // negative 는 모델이 부정형으로 표기한 문항(v5 프롬프트 규칙: 학습 항목당 1문항), call 은 이 문항을 낸 호출(plannedCalls 의 위치)
    public record ConceptQuizResult(QuizCommand quiz, Integer conceptIndex, int group, LinkError linkError,
                                    boolean overflow, boolean negative, int call) {
    }

    // 호출 하나의 관측 — concepts 는 담당 개념 번호, dropped 는 정제로 버린 수, error 는 파싱 실패 사유(정상이면 null)
    public record CallOutcome(int group, List<Integer> concepts, int returned, int dropped, String error) {
    }

    // plannedCalls: 실제로 보낸 호출 계획(그룹·담당 개념·원문) — 판정 단계가 같은 원문·개념으로 다시 묻는다
    public record Generation(List<ConceptQuizResult> quizzes, List<LlmCallRecord> calls, List<CallOutcome> outcomes,
                             List<Call> plannedCalls) {
    }

    public Generation generate(List<Fragment> fragments, ConceptPlan plan, int perConcept, String modelId) {
        return generate(fragments, plan, perConcept, modelId, ConceptOptions.DEFAULT_QUIZ_PROMPT);
    }

    // quizPrompt: 생성 시스템 프롬프트 버전(v4 운영 / v5 실험) — ConceptPromptProvider.quizSystemPrompt(version)
    public Generation generate(List<Fragment> fragments, ConceptPlan plan, int perConcept, String modelId,
                               String quizPrompt) {
        List<Call> calls = planCalls(fragments, plan);
        List<CompletableFuture<CallResult>> futures = new ArrayList<>();
        for (int i = 0; i < calls.size(); i++) {
            Call call = calls.get(i);
            int callIndex = i;
            futures.add(CompletableFuture.supplyAsync(
                    () -> limiter.run(() -> generateOne(call, callIndex, plan, perConcept, modelId, quizPrompt)),
                    executor));
        }
        List<CallResult> results;
        try {
            results = futures.stream().map(CompletableFuture::join).toList();
        } catch (CompletionException e) {
            if (e.getCause() instanceof RuntimeException cause) {
                throw cause;
            }
            throw e;
        }
        List<ConceptQuizResult> quizzes = new ArrayList<>();
        List<LlmCallRecord> records = new ArrayList<>();
        List<CallOutcome> outcomes = new ArrayList<>();
        Map<Integer, Integer> perConceptCount = new HashMap<>();
        for (CallResult result : results) {
            for (ConceptQuizResult quiz : result.quizzes()) {
                boolean overflow = false;
                if (quiz.conceptIndex() != null && quiz.linkError() == null) {
                    int count = perConceptCount.merge(quiz.conceptIndex(), 1, Integer::sum);
                    overflow = count > perConcept;
                }
                quizzes.add(new ConceptQuizResult(quiz.quiz(), quiz.conceptIndex(), quiz.group(), quiz.linkError(),
                        overflow, quiz.negative(), quiz.call()));
            }
            records.add(result.record());
            outcomes.add(result.outcome());
        }
        log.info("담당 개념 생성 완료 [calls={}, quizzes={}, linkErrors={}, model={}]", calls.size(), quizzes.size(),
                quizzes.stream().filter(q -> q.linkError() != null).count(), modelId);
        return new Generation(List.copyOf(quizzes), List.copyOf(records), List.copyOf(outcomes), List.copyOf(calls));
    }

    // 개념이 있는 그룹마다 호출 하나. 그룹 원문이 마진을 넘으면 개념마다 그 개념의 조각만으로 호출을 나눈다
    List<Call> planCalls(List<Fragment> fragments, ConceptPlan plan) {
        List<Call> calls = new ArrayList<>();
        for (ConceptGroup group : plan.groups()) {
            if (group.concepts().isEmpty()) {
                continue;
            }
            String markdown = GroupConceptExtractor.joinFragments(fragments, group.fragments());
            if (TokenEstimator.estimateTokens(markdown) <= maxInputTokens) {
                calls.add(new Call(group.index(), group.concepts(), markdown));
                continue;
            }
            log.info("그룹 원문이 토큰 마진을 넘어 개념 단위로 나눠 호출 [group={}, concepts={}]", group.index(),
                    group.concepts().size());
            for (int conceptIndex : group.concepts()) {
                Concept concept = plan.concept(conceptIndex);
                calls.add(new Call(group.index(), List.of(conceptIndex),
                        GroupConceptExtractor.joinFragments(fragments, concept.fragments())));
            }
        }
        return calls;
    }

    private CallResult generateOne(Call call, int callIndex, ConceptPlan plan, int perConcept, String modelId,
                                   String quizPrompt) {
        List<Concept> concepts = call.concepts().stream().map(plan::concept).toList();
        String userPrompt = promptProvider.quizUserPrompt(call.markdown(), concepts, perConcept);
        int maxOutput = Math.min(OUTPUT_TOKENS_CAP,
                OUTPUT_TOKENS_BASE + OUTPUT_TOKENS_PER_QUIZ * perConcept * concepts.size());
        long start = System.nanoTime();
        String response = "";
        String error = null;
        List<ConceptQuiz> parsed = List.of();
        try {
            response = llmClient.completeStructured(modelId, promptProvider.quizSystemPrompt(quizPrompt), userPrompt,
                    SCHEMA_NAME, LlmSchemas.QUIZZES_WITH_CONCEPT_SCHEMA, maxOutput);
            parsed = json.parseQuizzes(response);
        } catch (QuizJsonParseException e) {
            // 한 호출의 응답 불량이 실험 전체를 깨지 않게 — 빈 결과로 남기고 outcome 에 사유를 적는다
            log.warn("담당 개념 생성 응답 파싱 실패 [group={}, concepts={}]", call.group(), call.concepts(), e);
            error = e.getClass().getSimpleName() + (e.getMessage() == null ? "" : ": " + e.getMessage());
        }
        long durationMs = (System.nanoTime() - start) / 1_000_000;
        List<ConceptQuizResult> quizzes = new ArrayList<>();
        int dropped = 0;
        for (ConceptQuiz item : parsed) {
            QuizCommand quiz = item.quiz();
            if (RefusalQuizPolicy.isRefusal(quiz) || !quiz.isValid() || quiz.choices().size() != CHOICE_COUNT
                    || !quiz.hasValidChoices()) {
                dropped++;
                continue;
            }
            quizzes.add(new ConceptQuizResult(quiz, item.conceptIndex(), call.group(),
                    plan.linkError(call.group(), item.conceptIndex()), false, item.negative(), callIndex));
        }
        LlmCallRecord record = new LlmCallRecord("generate", call.group(), modelId,
                TokenEstimator.estimateTokens(userPrompt), TokenEstimator.estimateTokens(response), durationMs);
        return new CallResult(quizzes, record, new CallOutcome(call.group(), call.concepts(), parsed.size(), dropped,
                error));
    }

    // 호출 하나 — group 은 담당 그룹 번호, concepts 는 이 호출에 넘긴 담당 개념 번호, markdown 은 보낸 원문
    public record Call(int group, List<Integer> concepts, String markdown) {
        public Call {
            concepts = List.copyOf(concepts);
        }
    }

    private record CallResult(List<ConceptQuizResult> quizzes, LlmCallRecord record, CallOutcome outcome) {
    }
}
