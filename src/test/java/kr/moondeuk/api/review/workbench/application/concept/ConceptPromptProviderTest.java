package kr.moondeuk.api.review.workbench.application.concept;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.Test;

import kr.moondeuk.api.review.quiz.domain.QuizCommand;
import kr.moondeuk.api.review.workbench.application.concept.ConceptPromptProvider.VerifyQuiz;
import kr.moondeuk.api.review.generation.domain.sentence.ConceptPlan.Concept;
import kr.moondeuk.api.support.ConceptPrompts;

// 판정 사용자 프롬프트 — 원문·담당 개념·규칙표·번호 붙인 문항(보기 순서 그대로, 정답, 부정형 표기)이 한 호출에 다 들어간다
class ConceptPromptProviderTest {

    private final ConceptPromptProvider provider = ConceptPrompts.realProvider();

    @Test
    void 판정_프롬프트는_원문_개념_규칙표_번호_문항을_순서대로_담는다() {
        String prompt = provider.verifyUserPrompt("## 프로세스\n실행 중인 프로그램이다.",
                List.of(new Concept(3, "프로세스", "실행 중인 프로그램", List.of(0), 1, List.of())),
                List.of(new VerifyQuiz(new QuizCommand("프로세스란?", "실행 중인 프로그램",
                                List.of("실행 중인 프로그램", "저장된 프로그램", "스레드", "PCB")), false),
                        new VerifyQuiz(new QuizCommand("프로세스 상태가 아닌 것은?", "열림",
                                List.of("열림", "준비", "실행", "대기")), true)));

        assertThat(prompt).contains("실행 중인 프로그램이다.");
        assertThat(prompt).contains("[3] 프로세스: 실행 중인 프로그램");
        assertThat(prompt).contains("Q1. ").contains("A5. ").contains("X1. ").doesNotContain("OVERFLOW");
        int q1 = prompt.indexOf("[문항 1]");
        int q2 = prompt.indexOf("[문항 2]");
        assertThat(q1).isGreaterThan(prompt.indexOf("[3] 프로세스"));
        assertThat(q2).isGreaterThan(q1);
        String first = prompt.substring(q1, q2);
        assertThat(first).contains("프로세스란?").contains("1. 실행 중인 프로그램").contains("2. 저장된 프로그램")
                .contains("4. PCB").contains("정답: 실행 중인 프로그램").contains("negative: false");
        assertThat(prompt.substring(q2)).contains("negative: true");
    }
}
