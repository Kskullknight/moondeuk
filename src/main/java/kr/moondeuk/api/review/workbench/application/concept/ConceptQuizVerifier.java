package kr.moondeuk.api.review.workbench.application.concept;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.core.task.TaskExecutor;
import org.springframework.stereotype.Component;

import kr.moondeuk.api.review.generation.application.dto.LlmCallRecord;
import kr.moondeuk.api.review.generation.domain.TokenEstimator;
import kr.moondeuk.api.review.generation.exception.QuizJsonParseException;
import kr.moondeuk.api.review.generation.infrastructure.ai.LlmClient;
import kr.moondeuk.api.review.generation.infrastructure.ai.LlmConcurrencyLimiter;
import kr.moondeuk.api.review.generation.infrastructure.ai.LlmSchemas;
import kr.moondeuk.api.review.workbench.application.concept.ConceptJson.Verdict;
import kr.moondeuk.api.review.workbench.application.concept.ConceptPromptProvider.VerifyQuiz;
import kr.moondeuk.api.review.workbench.application.concept.ConceptQuizGenerator.Call;
import kr.moondeuk.api.review.workbench.application.concept.ConceptQuizGenerator.ConceptQuizResult;
import kr.moondeuk.api.review.workbench.application.concept.ConceptQuizGenerator.Generation;
import kr.moondeuk.api.review.generation.domain.sentence.ConceptPlan;
import kr.moondeuk.api.review.generation.domain.sentence.ConceptPlan.Concept;
import kr.moondeuk.api.review.workbench.domain.QuizRuleChecker;
import kr.moondeuk.api.review.workbench.domain.QuizSelection;
import kr.moondeuk.api.review.workbench.domain.QuizSelection.Decision;
import kr.moondeuk.api.review.workbench.domain.QuizSelection.Item;
import kr.moondeuk.api.review.workbench.domain.Violation;
import lombok.extern.slf4j.Slf4j;

// 과생성 문항의 규칙 판정·제거 — 생성 호출 1건마다 판정 호출 1건(같은 원문·담당 개념 + 그 호출의 문항 전부, 사용자 결정 10/14 A안).
// 코드 검사(QuizRuleChecker)와 판정 위반을 합쳐 QuizSelection 으로 제거·초과를 정한다. 판정 응답이 비거나 깨지거나 호출이
// 실패하면 그 호출은 fail-open(판정 위반 없음으로 두고 outcome.error 에 사유) — 실험이 통째로 죽지 않게. verify=false 면
// 호출도 코드 검사도 없이 전부 유지(대조군).
@Slf4j
@Component
public class ConceptQuizVerifier {

    static final String SCHEMA_NAME = "quiz_verdicts";
    // 추론 모델(gpt-6-luna)은 reasoning 토큰 1,200~1,400 이 출력 상한에 포함된다(10/14 실측, 512+200/문항은 3/13 호출이 잘림)
    static final int OUTPUT_TOKENS_PER_QUIZ = 300;
    static final int OUTPUT_TOKENS_BASE = 3072;
    static final int OUTPUT_TOKENS_CAP = 16384;

    private final LlmClient llmClient;
    private final ConceptPromptProvider promptProvider;
    private final TaskExecutor executor;
    private final LlmConcurrencyLimiter limiter;
    private final ConceptJson json = new ConceptJson();

    public ConceptQuizVerifier(LlmClient llmClient,
                               ConceptPromptProvider promptProvider,
                               @Qualifier("virtualTaskExecutor") TaskExecutor executor,
                               LlmConcurrencyLimiter limiter) {
        this.llmClient = llmClient;
        this.promptProvider = promptProvider;
        this.executor = executor;
        this.limiter = limiter;
    }

    // 판정 호출 하나의 관측 — quizzes 는 보낸 문항 수, verdicts 는 돌아온 판정 수, error 는 fail-open 사유(정상이면 null)
    public record VerifyOutcome(int call, int group, List<Integer> concepts, int quizzes, int verdicts, String error) {
    }

    // decisions 는 generation.quizzes() 와 같은 순서·길이. enabled=false 면 전부 유지, calls·outcomes 비어 있음
    public record Verification(boolean enabled, int overgenerate, String modelId, List<Decision> decisions,
                               List<LlmCallRecord> calls, List<VerifyOutcome> outcomes) {

        public long removedByRule() {
            return decisions.stream().filter(d -> d.removed() && !d.overflow()).count();
        }

        public long removedByOverflow() {
            return decisions.stream().filter(Decision::overflow).count();
        }
    }

    public Verification verify(ConceptPlan plan, Generation generation, ConceptOptions options, String modelId) {
        List<ConceptQuizResult> quizzes = generation.quizzes();
        if (!options.verify()) {
            List<Decision> kept = new ArrayList<>();
            for (int i = 0; i < quizzes.size(); i++) {
                kept.add(new Decision(i, false, false, List.of()));
            }
            return new Verification(false, options.overgenerate(), modelId, List.copyOf(kept), List.of(), List.of());
        }

        // 호출별 문항 묶음(생성 순서 유지)
        Map<Integer, List<Integer>> quizIndexesByCall = new HashMap<>();
        for (int i = 0; i < quizzes.size(); i++) {
            quizIndexesByCall.computeIfAbsent(quizzes.get(i).call(), k -> new ArrayList<>()).add(i);
        }
        List<CompletableFuture<CallResult>> futures = new ArrayList<>();
        for (int callIndex = 0; callIndex < generation.plannedCalls().size(); callIndex++) {
            List<Integer> indexes = quizIndexesByCall.get(callIndex);
            if (indexes == null || indexes.isEmpty()) {
                continue;
            }
            Call call = generation.plannedCalls().get(callIndex);
            int index = callIndex;
            futures.add(CompletableFuture.supplyAsync(
                    () -> limiter.run(() -> judgeOne(index, call, indexes, quizzes, plan, modelId)), executor));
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

        Map<Integer, List<Violation>> judgeViolations = new HashMap<>();
        List<LlmCallRecord> records = new ArrayList<>();
        List<VerifyOutcome> outcomes = new ArrayList<>();
        for (CallResult result : results) {
            judgeViolations.putAll(result.violations());
            records.add(result.record());
            outcomes.add(result.outcome());
        }
        List<Item> items = new ArrayList<>();
        for (int i = 0; i < quizzes.size(); i++) {
            ConceptQuizResult quiz = quizzes.get(i);
            List<Violation> violations = new ArrayList<>(QuizRuleChecker.check(quiz.quiz()));
            violations.addAll(judgeViolations.getOrDefault(i, List.of()));
            items.add(new Item(quiz.linkError() == null ? quiz.conceptIndex() : null, violations));
        }
        List<Decision> decisions = QuizSelection.select(items, options.quizzesPerConcept());
        log.info("규칙 판정 완료 [calls={}, quizzes={}, removedByRule={}, removedByOverflow={}, model={}]", results.size(),
                quizzes.size(), decisions.stream().filter(d -> d.removed() && !d.overflow()).count(),
                decisions.stream().filter(Decision::overflow).count(), modelId);
        return new Verification(true, options.overgenerate(), modelId, decisions, List.copyOf(records),
                List.copyOf(outcomes));
    }

    // 호출 하나 — 돌아온 판정의 quiz 번호(1-base, 이 호출 안 순서)를 전체 문항 인덱스로 되돌린다. 범위 밖 번호는 무시
    private CallResult judgeOne(int callIndex, Call call, List<Integer> indexes, List<ConceptQuizResult> quizzes,
                                ConceptPlan plan, String modelId) {
        List<Concept> concepts = call.concepts().stream().map(plan::concept).toList();
        List<VerifyQuiz> targets = indexes.stream()
                .map(i -> new VerifyQuiz(quizzes.get(i).quiz(), quizzes.get(i).negative())).toList();
        String userPrompt = promptProvider.verifyUserPrompt(call.markdown(), concepts, targets);
        int maxOutput = Math.min(OUTPUT_TOKENS_CAP, OUTPUT_TOKENS_BASE + OUTPUT_TOKENS_PER_QUIZ * targets.size());
        long start = System.nanoTime();
        String response = "";
        String error = null;
        List<Verdict> verdicts = List.of();
        try {
            response = llmClient.completeStructured(modelId, promptProvider.jsonSystemPrompt(), userPrompt, SCHEMA_NAME,
                    LlmSchemas.QUIZ_VERDICTS_SCHEMA, maxOutput);
            verdicts = json.parseVerdicts(response == null ? "" : response);
            if (verdicts.size() < targets.size()) {
                // 부분 응답 — 돌아온 판정은 적용하되, 빠진 문항은 판정 없이 유지됐음을 남긴다
                error = "verdicts " + verdicts.size() + "/" + targets.size()
                        + (verdicts.isEmpty() ? " (응답 누락)" : " (부분 응답)");
            }
        } catch (QuizJsonParseException e) {
            log.warn("규칙 판정 응답 파싱 실패 [call={}, group={}]", callIndex, call.group(), e);
            error = e.getClass().getSimpleName() + (e.getMessage() == null ? "" : ": " + e.getMessage());
        } catch (RuntimeException e) {
            // fail-open — 판정 호출 실패로 생성 결과까지 잃지 않는다
            log.warn("규칙 판정 호출 실패 [call={}, group={}]", callIndex, call.group(), e);
            error = e.getClass().getSimpleName() + (e.getMessage() == null ? "" : ": " + e.getMessage());
        }
        long durationMs = (System.nanoTime() - start) / 1_000_000;
        Map<Integer, List<Violation>> violations = new HashMap<>();
        for (Verdict verdict : verdicts) {
            int position = verdict.quiz() - 1;
            if (position < 0 || position >= indexes.size()) {
                continue;
            }
            violations.merge(indexes.get(position), verdict.violations(), (a, b) -> {
                List<Violation> merged = new ArrayList<>(a);
                merged.addAll(b);
                return merged;
            });
        }
        LlmCallRecord record = new LlmCallRecord("verify", call.group(), modelId,
                TokenEstimator.estimateTokens(userPrompt), TokenEstimator.estimateTokens(response == null ? "" : response),
                durationMs);
        return new CallResult(violations, record, new VerifyOutcome(callIndex, call.group(), call.concepts(),
                targets.size(), verdicts.size(), error));
    }

    private record CallResult(Map<Integer, List<Violation>> violations, LlmCallRecord record, VerifyOutcome outcome) {
    }
}
