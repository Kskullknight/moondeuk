package kr.moondeuk.api.support;

import org.springframework.core.io.ClassPathResource;

import kr.moondeuk.api.review.generation.infrastructure.ai.ClusterPromptProvider;

// 실제 classpath 템플릿으로 ClusterPromptProvider를 생성하는 테스트 팩토리 (DEV-417)
public final class ClusterPrompts {

    private ClusterPrompts() {
    }

    public static ClusterPromptProvider realProvider() {
        return new ClusterPromptProvider(
                new ClassPathResource("prompts/cluster-extract-system.st"),
                new ClassPathResource("prompts/cluster-extract-user.st"),
                new ClassPathResource("prompts/cluster-generation-instruction.st"),
                new ClassPathResource("prompts/cluster-generation-instruction-plain.st"),
                new ClassPathResource("prompts/cluster-goal-user.st"),
                new ClassPathResource("prompts/cluster-goal-system.st"));
    }
}
