package kr.moondeuk.api.review.generation.infrastructure.ai;

import kr.moondeuk.api.review.generation.application.dto.ConceptExtraction;
import kr.moondeuk.api.review.generation.application.dto.SegmentImportance;
import kr.moondeuk.api.review.generation.infrastructure.ai.openai.OpenAiLlmClient;
import kr.moondeuk.api.review.generation.infrastructure.ai.openrouter.OpenRouterOpenAIClient;
import kr.moondeuk.api.review.quiz.domain.QuizCommand;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.Primary;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * 모델 ID 로 벤더를 고르는 LlmClient (기본 주입 대상).
 *
 * 모든 호출이 같은 규칙을 따른다(DEV-596·DEV-700): "openrouter:" 접두사 모델은 OpenRouterOpenAIClient, "openai:" 는 OpenAiLlmClient(OpenAI 직접),
 * 그 외는 Bedrock SDK 클라이언트. 접두사는 "어느 클라이언트·어느 키로 보내는가"를 1:1 로 가리킨다.
 * 모델이 null·공백이면 숨은 기본값으로 보내지 않고 즉시 거부한다 — 호출자가 모델을 빠뜨린 버그가 조용히 Bedrock 으로 가지 않게.
 * 운영 경로는 GenerationModels(CLUSTER_GENERATION_MODEL_ID·FOLDER_TITLE_MODEL_ID)와 PDF_TRANSCRIBE_MODEL_ID 로 모델을 넘긴다.
 * Bedrock 은 빈 이름으로 받는다(통합 테스트가 같은 이름을 FakeLlmClient 로 덮어쓴다). OpenAI·OpenRouter 는 구체 타입으로 받는다.
 */
@Primary
@Component
public class RoutingLlmClient implements LlmClient {

    private final LlmClient bedrock;
    private final OpenAiLlmClient openAi;
    private final OpenRouterOpenAIClient openRouter;

    public RoutingLlmClient(@Qualifier("sdkBedrockLlmClient") LlmClient bedrock, OpenAiLlmClient openAi,
                            OpenRouterOpenAIClient openRouter) {
        this.bedrock = bedrock;
        this.openAi = openAi;
        this.openRouter = openRouter;
    }

    private LlmClient byModel(String modelId) {
        if (modelId == null || modelId.isBlank()) {
            throw new IllegalArgumentException("LLM 호출에 모델 ID 가 없습니다 — 호출자가 역할별 모델을 넘겨야 합니다");
        }
        if (modelId.startsWith(OpenRouterOpenAIClient.MODEL_PREFIX)) {
            return openRouter;
        }
        return modelId.startsWith(OpenAiLlmClient.MODEL_PREFIX) ? openAi : bedrock;
    }

    @Override
    public List<QuizCommand> generateQuizCommands(String modelId, QuizSourceDocument source, String query) {
        return byModel(modelId).generateQuizCommands(modelId, source, query);
    }

    @Override
    public String summarize(String modelId, String systemPrompt, String userPrompt, int maxOutputTokens) {
        return byModel(modelId).summarize(modelId, systemPrompt, userPrompt, maxOutputTokens);
    }

    @Override
    public List<QuizCommand> generateQuizCommandsFromMarkdown(String modelId, String markdown, String keywordInstruction) {
        return byModel(modelId).generateQuizCommandsFromMarkdown(modelId, markdown, keywordInstruction);
    }

    @Override
    public List<SegmentImportance> rateSegments(String modelId, String systemPrompt, String userPrompt,
                                                int segmentCount) {
        return byModel(modelId).rateSegments(modelId, systemPrompt, userPrompt, segmentCount);
    }

    @Override
    public ConceptExtraction extractConcepts(String modelId, String systemPrompt, String userPrompt) {
        return byModel(modelId).extractConcepts(modelId, systemPrompt, userPrompt);
    }

    @Override
    public String completeStructured(String modelId, String systemPrompt, String userPrompt, String schemaName,
                                     String schemaJson, int maxOutputTokens) {
        return byModel(modelId).completeStructured(modelId, systemPrompt, userPrompt, schemaName, schemaJson,
                maxOutputTokens);
    }

    @Override
    public String transcribeDocument(String modelId, String documentUrl, String systemPrompt, String userPrompt,
                                     int maxOutputTokens) {
        return byModel(modelId).transcribeDocument(modelId, documentUrl, systemPrompt, userPrompt, maxOutputTokens);
    }

    @Override
    public LlmResponseParser.TranscribedDocument transcribeDocumentPages(String modelId, String documentUrl,
                                                                        String systemPrompt, String userPrompt,
                                                                        int maxOutputTokens) {
        return byModel(modelId).transcribeDocumentPages(modelId, documentUrl, systemPrompt, userPrompt,
                maxOutputTokens);
    }

    @Override
    public String generateFolderTitle(String modelId, String systemPrompt, String userPrompt) {
        return byModel(modelId).generateFolderTitle(modelId, systemPrompt, userPrompt);
    }
}
