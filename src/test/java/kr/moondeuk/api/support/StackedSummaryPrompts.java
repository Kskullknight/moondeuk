package kr.moondeuk.api.support;

import kr.moondeuk.api.review.generation.infrastructure.ai.StackedSummaryPromptProvider;
import org.springframework.core.io.ClassPathResource;

// 실제 classpath 템플릿으로 StackedSummaryPromptProvider를 생성하는 테스트 팩토리 (DEV-415)
public final class StackedSummaryPrompts {

    private StackedSummaryPrompts() {
    }

    public static StackedSummaryPromptProvider realProvider() {
        return new StackedSummaryPromptProvider(
                new ClassPathResource("prompts/stacked-summary-system.st"),
                new ClassPathResource("prompts/stacked-summary-first.st"),
                new ClassPathResource("prompts/stacked-summary-rolling.st"),
                new ClassPathResource("prompts/stacked-summary-compress.st"),
                new ClassPathResource("prompts/stacked-allocate-system.st"),
                new ClassPathResource("prompts/stacked-allocate-user.st"),
                new ClassPathResource("prompts/stacked-generation-count.st"),
                new ClassPathResource("prompts/stacked-generation-context.st"));
    }
}
