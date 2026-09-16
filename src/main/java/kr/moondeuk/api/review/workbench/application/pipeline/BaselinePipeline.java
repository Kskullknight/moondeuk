package kr.moondeuk.api.review.workbench.application.pipeline;

import kr.moondeuk.api.review.generation.application.dto.LlmCallRecord;
import kr.moondeuk.api.review.generation.domain.TokenEstimator;
import kr.moondeuk.api.review.generation.infrastructure.ai.LlmClient;
import kr.moondeuk.api.review.generation.infrastructure.ai.StackedSummaryPromptProvider;
import kr.moondeuk.api.review.generation.infrastructure.ai.splitter.chunk.Chunk;
import kr.moondeuk.api.review.quiz.domain.QuizCommand;
import kr.moondeuk.api.review.workbench.domain.PipelineResult;
import kr.moondeuk.api.review.workbench.domain.PipelineResult.GeneratedQuiz;
import kr.moondeuk.api.review.workbench.domain.PipelineResult.Group;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

// 기준선 — 문서를 통째로 1회 생성 (현행 프로덕션 v4와 같은 입력·프롬프트). 출처를 알 수 없어 provenance는 null.
// 생성 모델은 컨텍스트의 generationModelId(null이면 프로덕션 기본).
// 요청 예산을 문항 수 지시문으로 덧붙여 v4 프롬프트의 상한(15)을 항상 덮어쓴다 — 워크벤치는 네 파이프라인의 문항 수를
// 통일해 비교하는 도구이므로 토글을 두지 않는다 (2026-09-10 결정). 프로덕션과의 차이는 이 지시문 한 줄뿐.
@Component
public class BaselinePipeline implements QuizPipeline {

    private final LlmClient llmClient;
    private final StackedSummaryPromptProvider promptProvider;

    public BaselinePipeline(@Qualifier("sdkBedrockLlmClient") LlmClient llmClient,
                            StackedSummaryPromptProvider promptProvider) {
        this.llmClient = llmClient;
        this.promptProvider = promptProvider;
    }

    @Override
    public String id() {
        return "baseline";
    }

    @Override
    public PipelineResult run(List<Chunk> chunks, PipelineContext context) {
        String markdown = chunks.stream().map(Chunk::getText).collect(Collectors.joining("\n\n"));
        long start = System.nanoTime();
        String instruction = promptProvider.countInstruction(context.totalBudget());
        List<QuizCommand> quizzes = context.generationModelId() == null
                ? llmClient.generateQuizCommandsFromMarkdown(markdown, instruction)
                : llmClient.generateQuizCommandsFromMarkdown(context.generationModelId(), markdown, instruction);
        long durationMs = (System.nanoTime() - start) / 1_000_000;
        int outputTokens = quizzes.stream()
                .mapToInt(q -> TokenEstimator.estimateTokens(q.question() + q.answer() + String.join("", q.choices())))
                .sum();
        return new PipelineResult(
                quizzes.stream().map(q -> new GeneratedQuiz(q.question(), q.answer(), q.choices(), null)).toList(),
                List.of(new Group(1, 0, chunks.size(), 0, null, quizzes.size(), quizzes.size())),
                List.of(new LlmCallRecord("generate", null, context.generationModelId(), TokenEstimator.estimateTokens(markdown) + TokenEstimator.estimateTokens(instruction),
                        outputTokens, durationMs)),
                Map.of("budget", context.totalBudget()));
    }
}
