package kr.moondeuk.api.review.generation.application;

import io.micrometer.core.instrument.MeterRegistry;
import kr.moondeuk.api.review.generation.domain.FolderNamingPolicy;
import kr.moondeuk.api.review.generation.infrastructure.ai.BedrockConcurrencyLimiter;
import kr.moondeuk.api.review.generation.infrastructure.ai.FolderTitlePromptProvider;
import kr.moondeuk.api.review.generation.infrastructure.ai.LlmClient;
import kr.moondeuk.api.review.quiz.domain.QuizCommand;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.stream.Collectors;

// 생성 완료 후 퀴즈 내용으로 폴더 제목을 만든다(DEV-567). 어떤 실패도 생성 결과를 깨지 않는다 —
// 호출 실패·빈 응답·비활성은 모두 기존 이름(파일명 유래 임시 이름)을 그대로 돌려준다.
@Slf4j
@Component
public class FolderTitleGenerator {

    // 프롬프트에 싣는 질문 상한 — 파일 여러 개 폴더의 토큰 폭주 방지. 주제 파악에는 앞쪽 일부로 충분하다.
    static final int MAX_QUESTIONS = 30;

    private final LlmClient llmClient;
    private final FolderTitlePromptProvider prompts;
    private final FolderNamingPolicy namingPolicy;
    private final BedrockConcurrencyLimiter limiter;
    private final MeterRegistry meterRegistry;
    private final boolean enabled;
    private final String modelId;

    public FolderTitleGenerator(@Qualifier("sdkBedrockLlmClient") LlmClient llmClient,
                                FolderTitlePromptProvider prompts,
                                FolderNamingPolicy namingPolicy,
                                BedrockConcurrencyLimiter limiter,
                                MeterRegistry meterRegistry,
                                @Value("${app.review.generation.folder-title.enabled}") boolean enabled,
                                @Value("${app.review.generation.folder-title.model-id}") String modelId) {
        this.llmClient = llmClient;
        this.prompts = prompts;
        this.namingPolicy = namingPolicy;
        this.limiter = limiter;
        this.meterRegistry = meterRegistry;
        this.enabled = enabled;
        this.modelId = modelId;
    }

    public String generate(String fallbackName, List<QuizCommand> commands) {
        if (!enabled) {
            return fallbackName;
        }
        try {
            String title = limiter.run(() -> llmClient.generateFolderTitle(modelId,
                    prompts.systemPrompt(), prompts.userPrompt(questionList(commands))));
            if (title == null || title.isBlank()) {
                log.warn("폴더 제목 생성 응답이 비어 기존 이름을 유지합니다: {}", fallbackName);
                count("fallback");
                return fallbackName;
            }
            count("generated");
            return namingPolicy.fromUserInput(title);
        } catch (Exception e) {
            log.warn("폴더 제목 생성 실패 — 기존 이름을 유지합니다: {}", fallbackName, e);
            count("fallback");
            return fallbackName;
        }
    }

    private static String questionList(List<QuizCommand> commands) {
        return commands.stream()
                .limit(MAX_QUESTIONS)
                .map(command -> "- " + command.question())
                .collect(Collectors.joining("\n"));
    }

    private void count(String result) {
        meterRegistry.counter("quiz.generation.folder_title", "result", result).increment();
    }
}
