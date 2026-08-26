package kr.moondeuk.api.support;

import kr.moondeuk.api.review.generation.infrastructure.ai.LlmClient;
import kr.moondeuk.api.review.generation.infrastructure.ai.QuizSourceDocument;
import kr.moondeuk.api.review.quiz.domain.QuizCommand;

import java.util.List;

// 실 AWS 호출 없이 미리 지정한 QuizCommand를 반환한다.
// failNext로 1회 실패를, error로 특정 예외의 반복 실패를 시뮬레이션한다.
public class FakeLlmClient implements LlmClient {

    public List<QuizCommand> commands = List.of(new QuizCommand("DDD란?", "도메인 주도 설계",
            List.of("도메인 주도 설계", "데이터 주도 설계", "절차 지향 설계", "관점 지향 설계")));
    public boolean failNext;
    public RuntimeException error;
    public QuizSourceDocument lastSource;

    @Override
    public List<QuizCommand> generateQuizCommands(QuizSourceDocument source, String query) {
        lastSource = source;
        if (error != null) {
            throw error;
        }
        if (failNext) {
            failNext = false;
            throw new RuntimeException("LLM 호출 실패");
        }
        return commands;
    }

    // DEV-415 적층 실험용 — 어떤 모델 ID로 호출됐는지 확인할 수 있게 요약문에 모델을 새긴다.
    public String lastSummaryModelId;
    public String lastGeneratedMarkdown;

    @Override
    public String summarize(String modelId, String systemPrompt, String userPrompt, int maxOutputTokens) {
        lastSummaryModelId = modelId;
        if (error != null) {
            throw error;
        }
        return "가짜 요약 (" + modelId + ")";
    }

    @Override
    public List<QuizCommand> generateQuizCommandsFromMarkdown(String markdown) {
        lastGeneratedMarkdown = markdown;
        if (error != null) {
            throw error;
        }
        return commands;
    }

    public String lastKeywordInstruction;
    public String lastAllocateUserPrompt;

    @Override
    public List<QuizCommand> generateQuizCommandsFromMarkdown(String markdown, String keywordInstruction) {
        lastGeneratedMarkdown = markdown;
        lastKeywordInstruction = keywordInstruction;
        if (error != null) {
            throw error;
        }
        return commands;
    }

    // 워크벤치(DEV-442) — 어떤 생성 모델로 호출됐는지 기록
    public String lastGenerationModelId;

    @Override
    public List<QuizCommand> generateQuizCommandsFromMarkdown(String generationModelId, String markdown,
                                                              String keywordInstruction) {
        lastGenerationModelId = generationModelId;
        return keywordInstruction == null ? generateQuizCommandsFromMarkdown(markdown)
                : generateQuizCommandsFromMarkdown(markdown, keywordInstruction);
    }

    @Override
    public List<List<String>> allocateQuizKeywords(String generationModelId, String systemPrompt, String userPrompt,
                                                   int segmentCount) {
        lastGenerationModelId = generationModelId;
        return allocateQuizKeywords(systemPrompt, userPrompt, segmentCount);
    }

    // 세그먼트당 키워드 1개씩 배분한다 — "키워드1", "키워드2", ...
    @Override
    public List<List<String>> allocateQuizKeywords(String systemPrompt, String userPrompt, int segmentCount) {
        lastAllocateUserPrompt = userPrompt;
        if (error != null) {
            throw error;
        }
        List<List<String>> allocation = new java.util.ArrayList<>();
        for (int i = 0; i < segmentCount; i++) {
            allocation.add(List.of("키워드" + (i + 1)));
        }
        return allocation;
    }
}
