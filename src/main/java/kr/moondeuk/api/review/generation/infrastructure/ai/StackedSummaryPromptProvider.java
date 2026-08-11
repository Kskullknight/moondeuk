package kr.moondeuk.api.review.generation.infrastructure.ai;

import org.springframework.ai.chat.prompt.PromptTemplate;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.Resource;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.Map;

// 롤링 요약(적층) 프롬프트 — DEV-415 실험 전용. 템플릿은 resources/prompts/ 소속 (QuizPromptProvider 컨벤션).
// 특정 모델 전제 없이 작성한다 (OSS 요약 모델 5종 공용, 설계 문서 §4).
// 길이 정책: 길이 상한을 지시하지 않는다 — "개념 누락 없이 필요한 만큼만 압축"이 기본,
// 토큰 마진 초과 시에만 compressUserPrompt로 재압축한다 (설계 문서 §2).
@Component
public class StackedSummaryPromptProvider {

    private final String systemPrompt;
    private final String firstTemplate;
    private final String rollingTemplate;
    private final String compressTemplate;

    public StackedSummaryPromptProvider(
            @Value("classpath:prompts/stacked-summary-system.st") Resource systemResource,
            @Value("classpath:prompts/stacked-summary-first.st") Resource firstResource,
            @Value("classpath:prompts/stacked-summary-rolling.st") Resource rollingResource,
            @Value("classpath:prompts/stacked-summary-compress.st") Resource compressResource) {
        this.systemPrompt = read(systemResource);
        this.firstTemplate = read(firstResource);
        this.rollingTemplate = read(rollingResource);
        this.compressTemplate = read(compressResource);
    }

    public String systemPrompt() {
        return systemPrompt;
    }

    public String firstUserPrompt(String chunk1, String chunk2) {
        return new PromptTemplate(firstTemplate).render(Map.of("chunk1", chunk1, "chunk2", chunk2));
    }

    public String rollingUserPrompt(String previousSummary, String nextChunk) {
        return new PromptTemplate(rollingTemplate)
                .render(Map.of("previousSummary", previousSummary, "nextChunk", nextChunk));
    }

    public String compressUserPrompt(String summary) {
        return new PromptTemplate(compressTemplate).render(Map.of("summary", summary));
    }

    private static String read(Resource resource) {
        try {
            return resource.getContentAsString(StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException("프롬프트 템플릿을 읽을 수 없습니다: " + resource, e);
        }
    }
}
