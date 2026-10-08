package kr.moondeuk.api.review.generation.infrastructure.ai;

import org.springframework.ai.chat.prompt.PromptTemplate;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.Resource;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.Map;

// PDF 전사(DEV-422) 프롬프트 — 템플릿은 resources/prompts/ 소속 (StackedSummaryPromptProvider 컨벤션).
@Component
public class PdfTranscribePromptProvider {

    private final String systemPrompt;
    private final String userTemplate;
    private final String skipFirstTemplate;

    public PdfTranscribePromptProvider(
            @Value("classpath:prompts/pdf-transcribe-system.st") Resource systemResource,
            @Value("classpath:prompts/pdf-transcribe-user.st") Resource userResource,
            @Value("classpath:prompts/pdf-transcribe-user-skip-first.st") Resource skipFirstResource) {
        this.systemPrompt = read(systemResource);
        this.userTemplate = read(userResource);
        this.skipFirstTemplate = read(skipFirstResource);
    }

    public String systemPrompt() {
        return systemPrompt;
    }

    // 겹침 창(두 번째 창부터)은 첫 페이지가 이전 창의 마지막 페이지 — 문맥으로만 쓰고 전사에서 제외한다.
    // pageCount 는 이 창에서 실제로 받아 적을 페이지 수 — 응답 pages 의 최대 개수로 알린다(DEV-597)
    public String userPrompt(boolean skipFirstPage, int pageCount) {
        return new PromptTemplate(skipFirstPage ? skipFirstTemplate : userTemplate).render(Map.of("n", pageCount));
    }

    private static String read(Resource resource) {
        try {
            return resource.getContentAsString(StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException("프롬프트 템플릿을 읽을 수 없습니다: " + resource, e);
        }
    }
}
