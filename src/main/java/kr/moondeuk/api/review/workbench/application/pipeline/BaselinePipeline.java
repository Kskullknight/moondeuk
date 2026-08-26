package kr.moondeuk.api.review.workbench.application.pipeline;

import kr.moondeuk.api.review.generation.application.dto.LlmCallRecord;
import kr.moondeuk.api.review.generation.domain.TokenEstimator;
import kr.moondeuk.api.review.generation.infrastructure.ai.LlmClient;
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
@Component
public class BaselinePipeline implements QuizPipeline {

    private final LlmClient llmClient;

    public BaselinePipeline(@Qualifier("sdkBedrockLlmClient") LlmClient llmClient) {
        this.llmClient = llmClient;
    }

    @Override
    public String id() {
        return "baseline";
    }

    @Override
    public PipelineResult run(List<Chunk> chunks, PipelineContext context) {
        String markdown = chunks.stream().map(Chunk::getText).collect(Collectors.joining("\n\n"));
        long start = System.nanoTime();
        List<QuizCommand> quizzes = context.generationModelId() == null
                ? llmClient.generateQuizCommandsFromMarkdown(markdown)
                : llmClient.generateQuizCommandsFromMarkdown(context.generationModelId(), markdown, null);
        long durationMs = (System.nanoTime() - start) / 1_000_000;
        int outputTokens = quizzes.stream()
                .mapToInt(q -> TokenEstimator.estimateTokens(q.question() + q.answer() + String.join("", q.choices())))
                .sum();
        return new PipelineResult(
                quizzes.stream().map(q -> new GeneratedQuiz(q.question(), q.answer(), q.choices(), null)).toList(),
                List.of(new Group(1, 0, chunks.size(), 0, null, quizzes.size(), quizzes.size())),
                List.of(new LlmCallRecord("generate", null, context.generationModelId(), TokenEstimator.estimateTokens(markdown),
                        outputTokens, durationMs)),
                Map.of());
    }
}
