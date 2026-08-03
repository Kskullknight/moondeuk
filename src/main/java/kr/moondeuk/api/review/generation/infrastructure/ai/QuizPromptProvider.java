package kr.moondeuk.api.review.generation.infrastructure.ai;

import org.springframework.ai.chat.prompt.PromptTemplate;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.Resource;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.Map;

@Component
public class QuizPromptProvider {

    private final String systemPrompt;
    private final String userPromptTemplate;

    public QuizPromptProvider(
            @Value("classpath:prompts/quiz-system.st") Resource systemPromptResource,
            @Value("classpath:prompts/quiz-user.st") Resource userPromptResource) {
        this.systemPrompt = read(systemPromptResource);
        this.userPromptTemplate = read(userPromptResource);
    }

    public String systemPrompt() {
        return systemPrompt;
    }

    public String userPrompt(String query) {
        String safeQuery = (query == null || query.isBlank()) ? "없음" : query;
        return new PromptTemplate(userPromptTemplate).render(Map.of("query", safeQuery));
    }

    private String read(Resource resource) {
        try {
            return resource.getContentAsString(StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException("프롬프트 템플릿을 읽을 수 없습니다: " + resource, e);
        }
    }
}
