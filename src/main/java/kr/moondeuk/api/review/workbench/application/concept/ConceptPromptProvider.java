package kr.moondeuk.api.review.workbench.application.concept;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import org.springframework.ai.chat.prompt.PromptTemplate;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.Resource;
import org.springframework.stereotype.Component;

import kr.moondeuk.api.review.generation.infrastructure.ai.QuizPromptProvider;
import kr.moondeuk.api.review.quiz.domain.QuizCommand;
import kr.moondeuk.api.review.workbench.domain.QuizRule;
import kr.moondeuk.api.review.generation.domain.sentence.ConceptPlan.Concept;
import kr.moondeuk.api.review.generation.domain.sentence.FragmentSplitter.Fragment;

// 개념 단위 실험(워크벤치) 프롬프트 — 구간별 개념 추출·전역 병합·LLM 개념 분할·담당 개념 생성 지시.
// 생성 시스템·사용자 프롬프트는 운영 v4(QuizPromptProvider)를 그대로 쓰고 지시문만 덧붙인다 — 다른 파이프라인과 조건 통일.
// JSON 전용 시스템 프롬프트는 클러스터 개념 추출 것(cluster-extract-system.st)을 공유한다. 구간별 개념 추출만 지식 노드
// 지시문(concept-node-extract-system.st)을 시스템 프롬프트로 따로 쓴다 — 노드 = 정의·메커니즘·트레이드오프가 결합된 지식 단위.
@Component
public class ConceptPromptProvider {

    private final String jsonSystemPrompt;
    private final String nodeExtractSystemPrompt;
    private final String groupExtractUserTemplate;
    private final String mergeUserTemplate;
    private final String generationInstructionTemplate;
    private final String segmentationUserTemplate;
    private final String quizSystemPromptV5;
    private final String verifyUserTemplate;
    private final QuizPromptProvider quizPromptProvider;

    public ConceptPromptProvider(
            @Value("classpath:prompts/cluster-extract-system.st") Resource jsonSystemResource,
            @Value("classpath:prompts/concept-node-extract-system.st") Resource nodeExtractSystemResource,
            @Value("classpath:prompts/concept-group-extract-user.st") Resource groupExtractUserResource,
            @Value("classpath:prompts/concept-merge-user.st") Resource mergeUserResource,
            @Value("classpath:prompts/concept-generation-instruction.st") Resource generationInstructionResource,
            @Value("classpath:prompts/concept-segmentation-user.st") Resource segmentationUserResource,
            @Value("classpath:prompts/quiz-system-v5.st") Resource quizSystemV5Resource,
            @Value("classpath:prompts/concept-verify-user.st") Resource verifyUserResource,
            QuizPromptProvider quizPromptProvider) {
        this.jsonSystemPrompt = read(jsonSystemResource);
        this.nodeExtractSystemPrompt = read(nodeExtractSystemResource);
        this.groupExtractUserTemplate = read(groupExtractUserResource);
        this.mergeUserTemplate = read(mergeUserResource);
        this.generationInstructionTemplate = read(generationInstructionResource);
        this.segmentationUserTemplate = read(segmentationUserResource);
        this.quizSystemPromptV5 = read(quizSystemV5Resource);
        this.verifyUserTemplate = read(verifyUserResource);
        this.quizPromptProvider = quizPromptProvider;
    }

    // 추출·병합·분할 공용 — "요청된 JSON 형식으로만 답합니다"
    public String jsonSystemPrompt() {
        return jsonSystemPrompt;
    }

    // 구간별 지식 노드 추출 시스템 프롬프트 — 추출 규칙·출력 스키마(title·summary·key_mechanisms·trade_offs) 지시
    public String nodeExtractSystemPrompt() {
        return nodeExtractSystemPrompt;
    }

    // 구간(조각 묶음) 하나의 지식 노드 추출 사용자 프롬프트 — 문서 + 상한(최대 max 개)
    public String groupExtractUserPrompt(String document, int max) {
        return new PromptTemplate(groupExtractUserTemplate).render(Map.of("document", document, "max", max));
    }

    // 전역 병합 — 병합 전 후보를 "[번호] 개념명: 정의 (구간 g)" 로 나열
    public String mergeUserPrompt(List<CandidateConcept> candidates) {
        String lines = candidates.stream()
                .map(c -> "[%d] %s: %s (구간 %d)".formatted(c.index(), c.name(), c.definition(), c.group()))
                .collect(Collectors.joining("\n"));
        return new PromptTemplate(mergeUserTemplate).render(Map.of("concepts", lines));
    }

    // LLM 개념 분할 — 번호 붙인 조각 전문
    public String segmentationUserPrompt(List<Fragment> fragments) {
        String numbered = fragments.stream()
                .map(f -> "[%d] %s".formatted(f.index() + 1, f.text()))
                .collect(Collectors.joining("\n\n"));
        return new PromptTemplate(segmentationUserTemplate).render(Map.of("fragments", numbered));
    }

    public String quizSystemPrompt() {
        return quizPromptProvider.systemPrompt();
    }

    // 생성 시스템 프롬프트 버전(슬롯 옵션 quizPrompt) — v4: 운영 QuizPromptProvider, v5: 워크벤치 실험 프롬프트(quiz-system-v5.st,
    // 2026-10-14 사용자 제공 — 학습 항목 식별·유형 선택·반환 전 검증 포함). 그 외 값은 거부
    public String quizSystemPrompt(String version) {
        return switch (version) {
            case "v4" -> quizPromptProvider.systemPrompt();
            case "v5" -> quizSystemPromptV5;
            default -> throw new IllegalArgumentException("quizPrompt 는 v4 또는 v5: " + version);
        };
    }

    // 생성 사용자 프롬프트 — 자료 → v4 생성 지시 → 담당 개념 지시 순서(OpenAiLlmClient.generateQuizCommandsFromMarkdown 와 같게)
    public String quizUserPrompt(String markdown, List<Concept> concepts, int perConcept) {
        String lines = concepts.stream()
                .map(c -> "[%d] %s: %s".formatted(c.index(), c.name(), c.definition()))
                .collect(Collectors.joining("\n"));
        String instruction = new PromptTemplate(generationInstructionTemplate)
                .render(Map.of("concepts", lines, "perConcept", perConcept));
        return markdown + "\n\n" + quizPromptProvider.userPrompt("") + "\n\n" + instruction;
    }

    // 판정 대상 문항 하나 — 보기는 생성 응답 순서 그대로(v5 규칙: 1 정답·2 혼동·3 같은 범주·4 인접), negative 는 모델 표기
    public record VerifyQuiz(QuizCommand quiz, boolean negative) {
    }

    // 규칙 판정 사용자 프롬프트 — 생성 호출과 같은 원문·담당 개념 + 규칙표(QuizRule.checklist) + 번호 붙인 문항. 시스템 프롬프트는
    // jsonSystemPrompt(). 템플릿 자리표시자는 document·concepts·rules·quizzes (템플릿 본문에 리터럴 중괄호를 두면 StringTemplate 이 거부한다)
    public String verifyUserPrompt(String markdown, List<Concept> concepts, List<VerifyQuiz> quizzes) {
        String conceptLines = concepts.stream()
                .map(c -> "[%d] %s: %s".formatted(c.index(), c.name(), c.definition()))
                .collect(Collectors.joining("\n"));
        StringBuilder quizLines = new StringBuilder();
        for (int i = 0; i < quizzes.size(); i++) {
            VerifyQuiz item = quizzes.get(i);
            QuizCommand quiz = item.quiz();
            quizLines.append("[문항 ").append(i + 1).append("]\n질문: ").append(quiz.question()).append('\n');
            for (int c = 0; c < quiz.choices().size(); c++) {
                quizLines.append(c + 1).append(". ").append(quiz.choices().get(c)).append('\n');
            }
            quizLines.append("정답: ").append(quiz.answer()).append("\nnegative: ").append(item.negative()).append("\n\n");
        }
        return new PromptTemplate(verifyUserTemplate).render(Map.of(
                "document", markdown == null ? "" : markdown,
                "concepts", conceptLines,
                "rules", QuizRule.checklist(),
                "quizzes", quizLines.toString().strip()));
    }

    // 병합 전 후보 개념 — index 는 전 구간을 통틀어 1-base, group 은 1-base 구간 번호
    public record CandidateConcept(int index, String name, String definition, int group) {
    }

    private static String read(Resource resource) {
        try {
            return resource.getContentAsString(StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException("프롬프트 템플릿을 읽을 수 없습니다: " + resource, e);
        }
    }
}
