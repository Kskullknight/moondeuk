package kr.moondeuk.api.review.generation.infrastructure.ai;

import kr.moondeuk.api.review.generation.application.dto.ConceptExtraction;
import kr.moondeuk.api.review.generation.application.dto.SegmentImportance;
import kr.moondeuk.api.review.generation.infrastructure.ai.openai.OpenAiLlmClient;
import kr.moondeuk.api.review.quiz.domain.QuizCommand;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.Primary;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * 모델 ID 로 벤더를 고르는 LlmClient (기본 주입 대상).
 *
 * "openai:" 접두사 모델은 OpenAiLlmClient, 그 외(null 포함)는 Bedrock SDK 클라이언트로 간다.
 * 모델 인자가 없는 메서드(WHOLE_FILE·모델 미지정 오버로드)는 항상 Bedrock. 운영 cluster 경로는 CLUSTER_GENERATION_MODEL_ID·
 * PDF_TRANSCRIBE_MODEL_ID 로 모델을 넘기므로 "openai:" 값이면 OpenAI 로 간다(DEV-590).
 * PDF 텍스트 변환(transcribeDocument)도 모델 접두사로 분기한다(워크벤치 텍스트 변환 모델 목록에 openai: 모델이 있다).
 * Bedrock 은 빈 이름으로 받는다(통합 테스트가 같은 이름을 FakeLlmClient 로 덮어쓴다). OpenAI 는 구체 타입으로 받아
 * LlmClient 빈이 셋(sdk·springAi·router)이어도 모호하지 않다.
 */
@Primary
@Component
public class RoutingLlmClient implements LlmClient {

    private final LlmClient bedrock;
    private final OpenAiLlmClient openAi;

    public RoutingLlmClient(@Qualifier("sdkBedrockLlmClient") LlmClient bedrock, OpenAiLlmClient openAi) {
        this.bedrock = bedrock;
        this.openAi = openAi;
    }

    private LlmClient byModel(String modelId) {
        return modelId != null && modelId.startsWith(OpenAiLlmClient.MODEL_PREFIX) ? openAi : bedrock;
    }

    @Override
    public List<QuizCommand> generateQuizCommands(QuizSourceDocument source, String query) {
        return bedrock.generateQuizCommands(source, query);
    }

    @Override
    public String summarize(String modelId, String systemPrompt, String userPrompt, int maxOutputTokens) {
        return byModel(modelId).summarize(modelId, systemPrompt, userPrompt, maxOutputTokens);
    }

    @Override
    public List<QuizCommand> generateQuizCommandsFromMarkdown(String markdown) {
        return bedrock.generateQuizCommandsFromMarkdown(markdown);
    }

    @Override
    public List<QuizCommand> generateQuizCommandsFromMarkdown(String markdown, String keywordInstruction) {
        return bedrock.generateQuizCommandsFromMarkdown(markdown, keywordInstruction);
    }

    @Override
    public List<QuizCommand> generateQuizCommandsFromMarkdown(String generationModelId, String markdown,
                                                              String keywordInstruction) {
        return byModel(generationModelId).generateQuizCommandsFromMarkdown(generationModelId, markdown, keywordInstruction);
    }

    @Override
    public List<SegmentImportance> rateSegments(String generationModelId, String systemPrompt, String userPrompt,
                                                int segmentCount) {
        return byModel(generationModelId).rateSegments(generationModelId, systemPrompt, userPrompt, segmentCount);
    }

    @Override
    public ConceptExtraction extractConcepts(String generationModelId, String systemPrompt, String userPrompt) {
        return byModel(generationModelId).extractConcepts(generationModelId, systemPrompt, userPrompt);
    }

    @Override
    public String transcribeDocument(String modelId, String documentUrl, String systemPrompt, String userPrompt,
                                     int maxOutputTokens) {
        return byModel(modelId).transcribeDocument(modelId, documentUrl, systemPrompt, userPrompt, maxOutputTokens);
    }

    // 폴더 제목 생성(DEV-567)은 운영 경로 전용 — FolderTitleGenerator가 Bedrock 빈을 직접 쓰지만,
    // 라우터 경유 호출도 같은 규칙(접두사 분기)을 따른다.
    @Override
    public String generateFolderTitle(String modelId, String systemPrompt, String userPrompt) {
        return byModel(modelId).generateFolderTitle(modelId, systemPrompt, userPrompt);
    }
}
