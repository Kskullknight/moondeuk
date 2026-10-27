package kr.moondeuk.api.review.generation.application.regenerate;

import kr.moondeuk.api.review.generation.application.regenerate.RegenerationPlan.LearningRecord;
import kr.moondeuk.api.review.generation.application.staged.StagedPrompts;
import kr.moondeuk.api.review.generation.domain.staged.ChunkOutcome.Concept;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * DEV-634 재생성 프롬프트 suffix — 약점 묶음(학습 기록)·정상 묶음(이전 문항) 렌더링과 생성 사용자 프롬프트 덧붙이기.
 * 템플릿은 운영 리소스(staged-regenerate-*-user.st)를 그대로 읽는다.
 */
class RegenerationPromptBuilderTest {

    private static final String WEAK_TEMPLATE = read("prompts/staged-regenerate-weak-user.st");
    private static final String NORMAL_TEMPLATE = read("prompts/staged-regenerate-normal-user.st");

    @Test
    void 약점_suffix에는_머리말과_개념명_이전문항_정답_고른보기가_있다() {
        String suffix = RegenerationPromptBuilder.weakSuffix(WEAK_TEMPLATE,
                List.of(new Concept(1, "개념A2", "정의A2")),
                List.of(record("개념A2", "질문2", "정답2", "오답2-1")));

        assertThat(suffix)
                .contains(RegenerationPromptBuilder.LEARNING_RECORD_HEADER)
                .contains("[1] 개념A2 — 이전 문항: \"질문2\" / 정답: \"정답2\" / 학습자가 고른 보기: \"오답2-1\"")
                .doesNotContain("{learningRecord}")
                .doesNotContain("(모르겠어요)");
    }

    @Test
    void 고른_보기가_null이면_모르겠어요로_쓴다() {
        String suffix = RegenerationPromptBuilder.weakSuffix(WEAK_TEMPLATE,
                List.of(new Concept(1, "개념A2", "정의A2")),
                List.of(record("개념A2", "질문2", "정답2", null)));

        assertThat(suffix).contains("[1] 개념A2 — 이전 문항: \"질문2\" / 정답: \"정답2\" / 학습자가 고른 보기: (모르겠어요)");
    }

    // Review Focus 2 — 퀴즈가 수정돼 지금 보기에 없는 문자열이어도 학습자가 실제로 고른 값을 그대로 보낸다
    @Test
    void 보기_밖_문자열도_그대로_넣는다() {
        String suffix = RegenerationPromptBuilder.weakSuffix(WEAK_TEMPLATE,
                List.of(new Concept(1, "개념A2", "정의A2")),
                List.of(record("개념A2", "질문2", "정답2", "지금은 없는 옛 보기")));

        assertThat(suffix).contains("학습자가 고른 보기: \"지금은 없는 옛 보기\"");
    }

    @Test
    void 정상_suffix에는_학습_기록_머리말이_없다() {
        String suffix = RegenerationPromptBuilder.normalSuffix(NORMAL_TEMPLATE,
                List.of(new Concept(1, "개념B1", "정의B1"), new Concept(2, "개념B2", "정의B2")),
                Map.of("개념B1", List.of("질문3"), "개념B2", List.of("질문4", "질문6")));

        assertThat(suffix)
                .doesNotContain(RegenerationPromptBuilder.LEARNING_RECORD_HEADER)
                .contains(RegenerationPromptBuilder.PREVIOUS_QUESTIONS_HEADER)
                .contains("[1] 개념B1 — 이전 문항: \"질문3\"")
                .contains("[2] 개념B2 — 이전 문항: \"질문4\" / \"질문6\"")
                .doesNotContain("{previousQuestions}");
    }

    // Review Focus 1 — 10개 묶음으로 잘려 번호가 다시 매겨져도 각 묶음 suffix 는 자기 개념 이름과 기록만 가진다
    @Test
    void 약점_개념_12개는_두_묶음_모두_자기_개념명을_가진다() {
        List<LearningRecord> records = new ArrayList<>();
        List<String> names = new ArrayList<>();
        for (int i = 1; i <= 12; i++) {
            String name = "개념%02d".formatted(i);
            names.add(name);
            records.add(record(name, "질문" + name, "정답" + name, "오답" + name));
        }
        List<Concept> first = bundle(names.subList(0, 10));
        List<Concept> second = bundle(names.subList(10, 12));

        String firstSuffix = RegenerationPromptBuilder.weakSuffix(WEAK_TEMPLATE, first, records);
        String secondSuffix = RegenerationPromptBuilder.weakSuffix(WEAK_TEMPLATE, second, records);

        assertThat(firstSuffix).contains("[1] 개념01 — ").contains("[10] 개념10 — ")
                .doesNotContain("개념11").doesNotContain("개념12");
        assertThat(secondSuffix).contains("[1] 개념11 — 이전 문항: \"질문개념11\"")
                .contains("[2] 개념12 — 이전 문항: \"질문개념12\"")
                .doesNotContain("개념01").doesNotContain("개념10");
    }

    @Test
    void withGenerateSuffix는_generateUser_뒤에만_붙인다() {
        StagedPrompts base = new StagedPrompts("ts", "tu", "cs", "cu", "gs", "gu", "fs", "fu");

        StagedPrompts result = RegenerationPromptBuilder.withGenerateSuffix(base, "SUFFIX");

        assertThat(result).isEqualTo(new StagedPrompts("ts", "tu", "cs", "cu", "gs", "gu\n\nSUFFIX", "fs", "fu"));
    }

    private static List<Concept> bundle(List<String> names) {
        List<Concept> concepts = new ArrayList<>();
        for (int i = 0; i < names.size(); i++) {
            concepts.add(new Concept(i + 1, names.get(i), "정의"));
        }
        return concepts;
    }

    private static LearningRecord record(String conceptName, String question, String answer, String selected) {
        return new LearningRecord("id-" + conceptName, conceptName, question, answer, selected);
    }

    private static String read(String path) {
        try {
            return new ClassPathResource(path).getContentAsString(StandardCharsets.UTF_8);
        } catch (IOException e) {
            // 리소스가 아직 없으면 빈 템플릿 — 테스트가 내용 단언에서 실패한다
            return "";
        }
    }
}
