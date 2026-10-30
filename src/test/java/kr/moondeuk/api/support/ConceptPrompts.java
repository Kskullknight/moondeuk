package kr.moondeuk.api.support;

import org.springframework.core.io.ClassPathResource;

import kr.moondeuk.api.review.generation.infrastructure.ai.QuizPromptProvider;
import kr.moondeuk.api.review.workbench.application.concept.ConceptPromptProvider;

// 실제 classpath 템플릿으로 개념 실험 프롬프트 공급자를 만드는 테스트 팩토리 (워크벤치 개념 단위 실험)
public final class ConceptPrompts {

    private ConceptPrompts() {
    }

    public static ConceptPromptProvider realProvider() {
        return new ConceptPromptProvider(
                new ClassPathResource("prompts/cluster-extract-system.st"),
                new ClassPathResource("prompts/concept-node-extract-system.st"),
                new ClassPathResource("prompts/concept-group-extract-user.st"),
                new ClassPathResource("prompts/concept-merge-user.st"),
                new ClassPathResource("prompts/concept-generation-instruction.st"),
                new ClassPathResource("prompts/concept-segmentation-user.st"),
                new ClassPathResource("prompts/quiz-system-v5.st"),
                new ClassPathResource("prompts/concept-verify-user.st"),
                new QuizPromptProvider(new ClassPathResource("prompts/quiz-system.st"),
                        new ClassPathResource("prompts/quiz-user.st")));
    }
}
