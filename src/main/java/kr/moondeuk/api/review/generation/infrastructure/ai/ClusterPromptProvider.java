package kr.moondeuk.api.review.generation.infrastructure.ai;

import org.springframework.ai.chat.prompt.PromptTemplate;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.Resource;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.Map;

// 클러스터 파이프라인(DEV-417) 프롬프트 — 실험 하네스(quiz-experiments/dev-417 generate.py)의 추출·컨텍스트 지시를 이식.
// 생성 시스템 프롬프트는 프로덕션 v4(QuizPromptProvider)를 그대로 쓰고, 여기서는 지시문만 만든다 (다른 파이프라인과 조건 통일).
@Component
public class ClusterPromptProvider {

    private final String extractSystemPrompt;
    private final String extractUserTemplate;
    private final String generationInstructionTemplate;
    private final String plainInstructionTemplate;
    private final String goalUserTemplate;
    private final String goalSystemPrompt;

    public ClusterPromptProvider(
            @Value("classpath:prompts/cluster-extract-system.st") Resource extractSystemResource,
            @Value("classpath:prompts/cluster-extract-user.st") Resource extractUserResource,
            @Value("classpath:prompts/cluster-generation-instruction.st") Resource generationInstructionResource,
            @Value("classpath:prompts/cluster-generation-instruction-plain.st") Resource plainInstructionResource,
            @Value("classpath:prompts/cluster-goal-user.st") Resource goalUserResource,
            @Value("classpath:prompts/cluster-goal-system.st") Resource goalSystemResource) {
        this.extractSystemPrompt = read(extractSystemResource);
        this.extractUserTemplate = read(extractUserResource);
        this.generationInstructionTemplate = read(generationInstructionResource);
        this.plainInstructionTemplate = read(plainInstructionResource);
        this.goalUserTemplate = read(goalUserResource);
        this.goalSystemPrompt = read(goalSystemResource);
    }

    // 학습 목표 요약용 시스템 프롬프트 — 평문 응답 (개념 추출용 "JSON으로만"을 쓰면 요약 모델이 JSON을 돌려준다)
    public String goalSystemPrompt() {
        return goalSystemPrompt;
    }

    // 학습 목표 요약만(개념 목록 없이) — 청크 그룹별 부분 요약과 그 병합에 같은 템플릿을 쓴다 (요약 모델용 평문 응답)
    public String goalUserPrompt(String document) {
        return new PromptTemplate(goalUserTemplate).render(Map.of("document", document));
    }

    public String extractSystemPrompt() {
        return extractSystemPrompt;
    }

    // 문서 전문 → 학습 목표·개념 목록 추출 요청
    public String extractUserPrompt(String document) {
        return new PromptTemplate(extractUserTemplate).render(Map.of("document", document));
    }

    // 클러스터 원문 생성 호출에 덧붙이는 지시 — 정확히 count문항 + 지엽 금지. learningGoal이 null이면 주입 없는 변형(실험 plain arm)
    public String generationInstruction(String learningGoal, int count) {
        if (learningGoal == null) {
            return new PromptTemplate(plainInstructionTemplate).render(Map.of("count", count));
        }
        return new PromptTemplate(generationInstructionTemplate).render(Map.of(
                "learningGoal", learningGoal, "count", count));
    }

    private static String read(Resource resource) {
        try {
            return resource.getContentAsString(StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException("프롬프트 템플릿을 읽을 수 없습니다: " + resource, e);
        }
    }
}
