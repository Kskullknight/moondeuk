package kr.moondeuk.api.review.workbench.application.staged;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import org.springframework.stereotype.Component;

import kr.moondeuk.api.review.generation.application.dto.LlmCallRecord;
import kr.moondeuk.api.review.generation.domain.RefusalQuizPolicy;
import kr.moondeuk.api.review.generation.domain.TokenEstimator;
import kr.moondeuk.api.review.generation.infrastructure.ai.LlmClient;
import kr.moondeuk.api.review.generation.infrastructure.ai.LlmConcurrencyLimiter;
import kr.moondeuk.api.review.generation.infrastructure.ai.LlmSchemas;
import kr.moondeuk.api.review.quiz.domain.QuizCommand;
import kr.moondeuk.api.review.workbench.application.concept.ConceptJson;
import kr.moondeuk.api.review.workbench.application.concept.ConceptJson.ConceptQuiz;
import kr.moondeuk.api.review.workbench.domain.staged.ChunkOutcome.Concept;
import kr.moondeuk.api.review.workbench.domain.staged.ChunkOutcome.GeneratedQuiz;
import lombok.extern.slf4j.Slf4j;

// 청크 원문 + 개념 → 개념당 N문항 구조화 생성(QUIZZES_WITH_EVIDENCE_SCHEMA — 문항마다 근거 원문 evidence 포함, 쪽수는 호출 측이 찾는다). 시스템 프롬프트는 요청의 generateSystem(기본 운영 v4),
// 사용자 프롬프트는 generateUser 의 {document}·{concepts}("[n] 이름: 정의" 줄)·{perConcept} 치환. 정제는 운영 sanitize 와 같다
// (거절 문항·빈 값·보기 4개 아님·정답 1개 아님 → dropped). conceptIndex 가 개념 범위 밖이면 null 로 두되 문항은 남긴다.
// 응답 JSON 이 깨지면 예외 전파 — 호출 측이 청크 FAILED 로 격리한다.
@Slf4j
@Component
public class GenerateStage {

    static final String KIND = "generate";
    static final String SCHEMA_NAME = "quizzes_with_evidence";
    static final int CHOICE_COUNT = 4;
    // 문항 하나 ≈ 150 토큰 + 근거 원문 ≈ 100 토큰, 개념 × N 문항에 여유. 상한 16k
    static final int OUTPUT_TOKENS_PER_QUIZ = 500;
    static final int OUTPUT_TOKENS_BASE = 1024;
    static final int OUTPUT_TOKENS_CAP = 16384;

    private final LlmClient llmClient;
    private final LlmConcurrencyLimiter limiter;
    private final ConceptJson json = new ConceptJson();

    public GenerateStage(LlmClient llmClient, LlmConcurrencyLimiter limiter) {
        this.llmClient = llmClient;
        this.limiter = limiter;
    }

    public record Result(List<GeneratedQuiz> quizzes, int dropped, LlmCallRecord call) {
        public Result {
            quizzes = List.copyOf(quizzes);
        }
    }

    public static int outputTokens(int perConcept, int conceptCount) {
        return Math.min(OUTPUT_TOKENS_CAP, OUTPUT_TOKENS_BASE + OUTPUT_TOKENS_PER_QUIZ * perConcept * conceptCount);
    }

    public Result run(String document, List<Concept> concepts, StagedPrompts prompts, String modelId, int perConcept,
                      int chunkIndex) {
        String conceptLines = concepts.stream()
                .map(c -> "[%d] %s: %s".formatted(c.index(), c.name(), c.definition()))
                .collect(Collectors.joining("\n"));
        String userPrompt = PromptText.render(prompts.generateUser(), Map.of(
                "document", document, "concepts", conceptLines, "perConcept", String.valueOf(perConcept)));
        int maxOutput = outputTokens(perConcept, concepts.size());
        long start = System.nanoTime();
        String response = limiter.run(() -> llmClient.completeStructured(modelId, prompts.generateSystem(), userPrompt,
                SCHEMA_NAME, LlmSchemas.QUIZZES_WITH_EVIDENCE_SCHEMA, maxOutput));
        long durationMs = (System.nanoTime() - start) / 1_000_000;

        List<GeneratedQuiz> quizzes = new ArrayList<>();
        int dropped = 0;
        for (ConceptQuiz item : json.parseQuizzes(response)) {
            QuizCommand quiz = item.quiz();
            if (RefusalQuizPolicy.isRefusal(quiz) || !quiz.isValid() || quiz.choices().size() != CHOICE_COUNT
                    || !quiz.hasValidChoices()) {
                dropped++;
                continue;
            }
            Integer conceptIndex = item.conceptIndex();
            if (conceptIndex != null && (conceptIndex < 1 || conceptIndex > concepts.size())) {
                conceptIndex = null;
            }
            quizzes.add(new GeneratedQuiz(quiz.question(), quiz.answer(), quiz.choices(), conceptIndex,
                    item.negative(), item.evidence(), List.of(), false));
        }
        LlmCallRecord call = new LlmCallRecord(KIND, chunkIndex, modelId, TokenEstimator.estimateTokens(userPrompt),
                TokenEstimator.estimateTokens(response), durationMs);
        log.info("단계 파이프라인 생성 [chunk={}, concepts={}, quizzes={}, dropped={}, model={}]", chunkIndex,
                concepts.size(), quizzes.size(), dropped, modelId);
        return new Result(quizzes, dropped, call);
    }
}
