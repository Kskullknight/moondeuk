package kr.moondeuk.api.review.report;

import kr.moondeuk.api.review.quiz.domain.Quiz;
import kr.moondeuk.api.review.reviewlog.domain.Grade;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * DEV-634 재생성 프롬프트 계약 — 재생성은 주제(topic)마다 단계 생성에 다시 들어가
 * {@code LlmClient.completeStructured(schemaName="quizzes_with_evidence")} 를 약점 묶음·정상 묶음으로 각 1회(비어 있으면 생략) 부른다.
 * FakeLlmClient 가 기록한 사용자 프롬프트로 내용을 확인한다. 약점 묶음은 학습 기록 머리말
 * {@code [학습 기록 — 이 학습자가 틀린 문항]} 로, 정상 묶음은 그 머리말이 없는 것으로 가른다.
 *
 * <p>시드({@link #seedRegenerableCycleWithExtraQuiz}): 주제A(개념A1·A2, 질문1·질문2 + A1 에 안 푼 질문5), 주제B(개념B1·B2, 질문3·질문4).
 * q2(개념A2)만 AGAIN(고른 보기 "오답2-1"). W=1 → 약점 2·정상 1씩(상한 없음)이라 정상 개념 A1·B1·B2 가 모두 올라간다.
 * → 주제A: 약점 {A2} + 정상 {A1} = 2회, 주제B: 정상 {B1,B2} = 1회(약점 묶음 없음). 총 3회.
 * 기본 시드(N=4)는 정상 슬롯이 2 라 §B 규칙으로 정상 개념 하나가 탈락한다 — 마지막 테스트가 그 가지치기를 박는다.
 */
class WeakRegenerationPromptApiTest extends WeakRegenerationApiTestSupport {

    @Test
    void 약점_묶음_프롬프트에는_틀린_문항의_학습_기록이_개념명_이전_문항_정답_고른_보기와_함께_들어간다() throws Exception {
        Seed seed = seedRegenerableCycleWithExtraQuiz("sub-regen-prompt-weak");
        Quiz wrong = seed.quizzes().get(1); // 질문2 / 정답2 / 고른 보기 오답2-1

        regenerateAccepted(seed.token(), seed);

        List<String> weakPrompts = weakPrompts();
        assertThat(weakPrompts).as("약점 묶음은 주제A 한 번만").hasSize(1);
        String weak = weakPrompts.get(0);
        assertThat(weak)
                .contains(LEARNING_RECORD_HEADER)
                .contains("개념A2")
                .contains("이전 문항").contains(wrong.getQuestion())
                .contains("정답").contains(wrong.getAnswer())
                .contains("학습자가 고른 보기").contains(wrongChoiceOf(wrong))
                .doesNotContain("(모르겠어요)");
    }

    @Test
    void 고른_보기가_없는_오답은_학습_기록에_모르겠어요로_표기된다() throws Exception {
        Seed seed = seedRegenerableCycleWithExtraQuiz("sub-regen-prompt-unknown");
        Quiz wrong = seed.quizzes().get(1);
        jdbcTemplate.update("UPDATE review_log SET selected_choice = NULL WHERE quiz_id = ?", wrong.getId());

        regenerateAccepted(seed.token(), seed);

        String weak = weakPrompts().get(0);
        assertThat(weak)
                .contains("개념A2").contains(wrong.getQuestion())
                .contains("(모르겠어요)")
                .doesNotContain(wrongChoiceOf(wrong));
    }

    @Test
    void 학습_기록에는_리포트_창_안_그_개념의_마지막_오답만_들어간다() throws Exception {
        Seed seed = seedRegenerableCycleWithExtraQuiz("sub-regen-prompt-last-wrong");
        Quiz wrong = seed.quizzes().get(1);
        // 기존 오답(10-06, 오답2-1) 뒤에 같은 퀴즈를 다른 보기로 다시 틀렸다(10-09, 오답2-2)
        saveLog(wrong.getId(), Grade.AGAIN, Instant.parse("2026-10-09T01:00:00Z"), "오답2-2");

        regenerateAccepted(seed.token(), seed);

        String weak = weakPrompts().get(0);
        assertThat(weak).contains("오답2-2").doesNotContain("오답2-1");
    }

    @Test
    void 정상_묶음_프롬프트에는_학습_기록_없이_정상_개념의_이전_문항이_들어간다() throws Exception {
        Seed seed = seedRegenerableCycleWithExtraQuiz("sub-regen-prompt-normal");
        List<Quiz> quizzes = seed.quizzes();

        regenerateAccepted(seed.token(), seed);

        List<String> normalPrompts = normalPrompts();
        assertThat(normalPrompts).as("정상 묶음은 주제A·주제B 각 한 번").hasSize(2);
        assertThat(normalPrompts).allSatisfy(prompt -> assertThat(prompt).doesNotContain(LEARNING_RECORD_HEADER));

        String topicA = normalPrompts.stream().filter(p -> p.contains("개념A1")).findFirst().orElseThrow();
        assertThat(topicA).contains(quizzes.get(0).getQuestion());
        String topicB = normalPrompts.stream().filter(p -> p.contains("개념B1")).findFirst().orElseThrow();
        assertThat(topicB)
                .contains("개념B2")
                .contains(quizzes.get(2).getQuestion())
                .contains(quizzes.get(3).getQuestion());
    }

    @Test
    void 약점_묶음에는_약점_개념만_정상_묶음에는_정상_개념만_올라간다() throws Exception {
        Seed seed = seedRegenerableCycleWithExtraQuiz("sub-regen-prompt-partition");

        regenerateAccepted(seed.token(), seed);

        assertThat(generateUserPrompts()).as("주제A 2회 + 주제B 1회").hasSize(3);
        String weak = weakPrompts().get(0);
        assertThat(weak).contains("개념A2").doesNotContain("개념A1").doesNotContain("개념B1").doesNotContain("개념B2");
        for (String normal : normalPrompts()) {
            assertThat(normal).doesNotContain("개념A2");
        }
        assertThat(normalConceptNamesAcrossPrompts()).containsExactly("개념A1", "개념B1", "개념B2");
    }

    @Test
    void 약점_묶음은_개념당_6문항_정상_묶음은_개념당_3문항을_요청한다() throws Exception {
        Seed seed = seedRegenerableCycleWithExtraQuiz("sub-regen-prompt-per-concept");

        regenerateAccepted(seed.token(), seed);

        // 과생성은 유지 수의 3배 — 약점 2개 유지 → 6개 요청, 정상 1개 유지 → 3개 요청
        assertThat(weakPrompts().get(0)).contains("정확히 6개씩").doesNotContain("정확히 3개씩");
        for (String normal : normalPrompts()) {
            assertThat(normal).contains("정확히 3개씩").doesNotContain("정확히 6개씩");
        }
    }

    // §F-1 개정(총량 상한 없음): 기본 시드 N=4, W=1 이어도 정상 개념 3개가 전부 1슬롯씩 받아 LLM 에 올라간다 —
    // 예전 규칙(정상 슬롯 = N − 2W = 2)에서는 하나가 탈락했다.
    @Test
    void 정상_개념은_세트_크기와_무관하게_전부_프롬프트에_올라간다() throws Exception {
        Seed seed = seedRegenerableCycle("sub-regen-prompt-prune");

        regenerateAccepted(seed.token(), seed);

        assertThat(weakPrompts()).hasSize(1);
        assertThat(normalConceptNamesAcrossPrompts()).containsExactlyInAnyOrder("개념A1", "개념B1", "개념B2");
        // 주제A 약점 1회 + 주제A 정상(A1) 1회 + 주제B 정상(B1·B2) 1회
        assertThat(generateUserPrompts()).hasSize(3);
    }

    // --- 헬퍼 ---

    private List<String> weakPrompts() {
        return generateUserPrompts().stream().filter(p -> p.contains(LEARNING_RECORD_HEADER)).toList();
    }

    private List<String> normalPrompts() {
        return generateUserPrompts().stream().filter(p -> !p.contains(LEARNING_RECORD_HEADER)).toList();
    }

    /** 정상 묶음 프롬프트들에 등장한 시드 개념명(정렬). */
    private Set<String> normalConceptNamesAcrossPrompts() {
        Set<String> names = new TreeSet<>();
        for (String prompt : normalPrompts()) {
            for (String name : List.of("개념A1", "개념A2", "개념B1", "개념B2")) {
                if (prompt.contains(name)) {
                    names.add(name);
                }
            }
        }
        return names;
    }
}
