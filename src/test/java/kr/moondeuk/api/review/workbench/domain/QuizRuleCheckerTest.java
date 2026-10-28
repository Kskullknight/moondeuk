package kr.moondeuk.api.review.workbench.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.Test;

import kr.moondeuk.api.review.quiz.domain.QuizCommand;
import kr.moondeuk.api.review.workbench.domain.Violation.Source;

// 코드로 재는 v5 규칙 — 글자 수·금지 문구·정답 노출·보기 중복/포함·정답 길이 편향. 판정 호출이 보는 규칙은 여기서 안 잰다.
class QuizRuleCheckerTest {

    private static QuizCommand quiz(String question, String answer, String... others) {
        return new QuizCommand(question, answer, List.of(answer, others[0], others[1], others[2]));
    }

    private static List<QuizRule> rulesOf(QuizCommand quiz) {
        return QuizRuleChecker.check(quiz).stream().map(Violation::rule).toList();
    }

    @Test
    void 규칙을_다_지킨_문항은_위반이_없다() {
        assertThat(QuizRuleChecker.check(quiz("프로세스의 상태 정보를 담는 자료구조는?", "PCB", "TCB", "페이지 테이블", "준비 큐")))
                .isEmpty();
    }

    @Test
    void Q1_질문이_55자를_넘으면_위반이다() {
        String longQuestion = "가".repeat(56) + "?";
        assertThat(rulesOf(quiz(longQuestion, "PCB", "TCB", "페이지 테이블", "준비 큐"))).containsExactly(QuizRule.Q1);
        assertThat(rulesOf(quiz("가".repeat(54) + "?", "PCB", "TCB", "페이지 테이블", "준비 큐"))).isEmpty();
    }

    @Test
    void Q2_보기_의존_문구가_있으면_위반이다() {
        assertThat(rulesOf(quiz("다음 중 PCB 에 대한 설명으로 옳은 것은?", "상태 정보 저장", "코드 저장", "힙 관리", "파일 열기")))
                .contains(QuizRule.Q2);
        assertThat(rulesOf(quiz("PCB 의 역할을 고르시오", "상태 정보 저장", "코드 저장", "힙 관리", "파일 열기")))
                .contains(QuizRule.Q2);
    }

    @Test
    void Q3_질문에_정답이_그대로_나오면_위반이다() {
        assertThat(rulesOf(quiz("PCB(프로세스 제어 블록)는 무엇을 저장하는 자료구조인가?", "프로세스 제어 블록", "TCB", "페이지 테이블", "준비 큐")))
                .contains(QuizRule.Q3);
        assertThat(rulesOf(quiz("준비 큐에서 프로세스를 고르는 주체는?", "준비 큐", "대기 큐", "디스크", "레지스터"))).contains(QuizRule.Q3);
        // 두 글자 이하 정답은 우연히 포함될 수 있어 재지 않는다
        assertThat(rulesOf(quiz("스택이 자라는 방향은?", "위", "아래", "좌", "우"))).doesNotContain(QuizRule.Q3);
        assertThat(rulesOf(quiz("커널 스레드를 직접 생성하고 관리하는 주체는?", "커널", "셸", "컴파일러", "링커"))).doesNotContain(QuizRule.Q3);
    }

    @Test
    void Q3_다른_합성어_안에_들어_있는_정답은_노출이_아니다() {
        // "멀티스레드" 안의 "스레드", "레지스터 문맥" 안의 "문맥" — 단어 경계가 없으면 다른 용어다
        assertThat(rulesOf(quiz("멀티스레드에서 나누어 수행하는 작업 단위는?", "스레드", "프로세스", "커널", "큐"))).doesNotContain(QuizRule.Q3);
        assertThat(rulesOf(quiz("레지스터 문맥을 저장하는 시점은?", "문맥 교환", "인터럽트", "시스템 호출", "종료"))).doesNotContain(QuizRule.Q3);
    }

    @Test
    void A1_정답이나_보기가_20자를_넘으면_위반이다() {
        String twentyOne = "가".repeat(21);
        String twenty = "가".repeat(20);
        assertThat(rulesOf(quiz("프로세스란?", twentyOne, "나", "다", "라"))).contains(QuizRule.A1);
        assertThat(rulesOf(quiz("프로세스란?", "가", twentyOne, "다", "라"))).as("오답 보기도 같은 상한").contains(QuizRule.A1);
        assertThat(rulesOf(quiz("프로세스란?", twenty, "나", "다", "라"))).doesNotContain(QuizRule.A1);
    }

    @Test
    void A6_모두_정답류_보기나_정규화_후_같은_보기가_있으면_위반이다() {
        assertThat(rulesOf(quiz("PCB 는?", "제어 블록", "모두 정답", "TCB", "큐"))).contains(QuizRule.A6);
        assertThat(rulesOf(quiz("PCB 는?", "제어 블록", "정답 없음", "TCB", "큐"))).contains(QuizRule.A6);
        assertThat(rulesOf(quiz("PCB 는?", "제어 블록", "제어블록", "TCB", "큐"))).contains(QuizRule.A6);
    }

    @Test
    void A6_한_보기가_다른_보기를_포함해도_합성어_형제면_위반이_아니다() {
        // "커널 스레드"·"스레드", "보류 준비 상태"·"준비 상태" 는 v5 가 요구하는 혼동 개념 쌍이다 — 의미 겹침 판단은 판정 호출에 맡긴다
        assertThat(rulesOf(quiz("CPU 가 처리하는 작업 단위는?", "스레드", "프로세스", "멀티태스킹", "커널 스레드"))).doesNotContain(QuizRule.A6);
        assertThat(rulesOf(quiz("CPU 를 기다리는 상태는?", "준비 상태", "실행 상태", "대기 상태", "보류 준비 상태"))).doesNotContain(QuizRule.A6);
        assertThat(rulesOf(quiz("타임 슬라이스 기본값(ms)은?", "100", "25", "50", "1"))).doesNotContain(QuizRule.A6);
    }

    @Test
    void A7_정답만_유독_길면_위반이다() {
        assertThat(rulesOf(quiz("문맥 교환의 비용은?", "레지스터 저장과 복원에 드는 시간과 캐시 무효화", "메모리", "디스크", "CPU")))
                .contains(QuizRule.A7);
        // 원어 병기 괄호는 길이에서 빼고 잰다 — "프로세스 제어 블록(PCB)" 은 보기들과 비슷한 길이
        assertThat(rulesOf(quiz("프로세스 정보를 담는 자료구조는?", "프로세스 제어 블록(PCB)", "준비 큐", "프로그램 카운터", "스택")))
                .doesNotContain(QuizRule.A7);
        // 보기들이 고루 길면 정답이 조금 더 길어도 위반 아님
        assertThat(rulesOf(quiz("문맥 교환의 비용은?", "레지스터 저장과 복원 시간", "메모리 할당과 해제 시간", "디스크 입출력 대기 시간", "캐시 무효화 시간")))
                .doesNotContain(QuizRule.A7);
    }

    @Test
    void 위반은_코드_출처와_사유를_갖는다() {
        Violation violation = QuizRuleChecker.check(quiz("가".repeat(60), "PCB", "TCB", "큐", "표")).get(0);
        assertThat(violation.source()).isEqualTo(Source.CODE);
        assertThat(violation.reason()).contains("60");
    }

    @Test
    void 체크리스트는_판정_규칙만_번호와_함께_나열한다() {
        String checklist = QuizRule.checklist();
        assertThat(checklist).contains("Q1.").contains("A5.").contains("X1.").contains("N1.");
        assertThat(checklist).doesNotContain("OVERFLOW");
    }
}
