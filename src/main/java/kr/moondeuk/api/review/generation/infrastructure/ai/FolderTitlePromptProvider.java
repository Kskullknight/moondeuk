package kr.moondeuk.api.review.generation.infrastructure.ai;

import org.springframework.ai.chat.prompt.PromptTemplate;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.Resource;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.Map;

// 폴더 제목 생성(DEV-567) 프롬프트 — 생성 완료 후 퀴즈 질문 목록에서 자료 주제를 뽑아 제목을 짓는다.
@Component
public class FolderTitlePromptProvider {

    private final String systemPrompt;
    private final String userTemplate;

    public FolderTitlePromptProvider(
            @Value("classpath:prompts/folder-title-system.st") Resource systemResource,
            @Value("classpath:prompts/folder-title-user.st") Resource userResource) {
        this.systemPrompt = read(systemResource);
        this.userTemplate = read(userResource);
    }

    public String systemPrompt() {
        return systemPrompt;
    }

    public String userPrompt(String questions) {
        return new PromptTemplate(userTemplate).render(Map.of("questions", questions));
    }

    private static String read(Resource resource) {
        try {
            return resource.getContentAsString(StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException("프롬프트 템플릿을 읽을 수 없습니다: " + resource, e);
        }
    }
}
