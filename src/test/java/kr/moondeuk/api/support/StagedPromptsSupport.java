package kr.moondeuk.api.support;

import org.springframework.core.io.ClassPathResource;

import kr.moondeuk.api.review.generation.infrastructure.ai.QuizPromptProvider;
import kr.moondeuk.api.review.workbench.application.staged.StagedPromptDefaults;

// 실제 classpath 템플릿으로 단계 파이프라인 기본 프롬프트를 만드는 테스트 팩토리 (ConceptPrompts 와 같은 방식)
public final class StagedPromptsSupport {

    private StagedPromptsSupport() {
    }

    public static StagedPromptDefaults realDefaults() {
        return new StagedPromptDefaults(
                new ClassPathResource("prompts/pdf-transcribe-system.st"),
                new ClassPathResource("prompts/pdf-transcribe-user.st"),
                new ClassPathResource("prompts/concept-group-extract-user.st"),
                new ClassPathResource("prompts/staged-generate-user.st"),
                new ClassPathResource("prompts/staged-filter-user.st"),
                new ClassPathResource("prompts/cluster-extract-system.st"),
                new QuizPromptProvider(new ClassPathResource("prompts/quiz-system.st"),
                        new ClassPathResource("prompts/quiz-user.st")));
    }
}
