package kr.moondeuk.api.review.workbench.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.Test;

import kr.moondeuk.api.review.workbench.domain.QuizSelection.Decision;
import kr.moondeuk.api.review.workbench.domain.QuizSelection.Item;
import kr.moondeuk.api.review.workbench.domain.Violation.Source;

// 과생성 문항의 제거 결정 — 위반이 하나라도 있으면 제거, 남은 것 중 개념당 유지 수를 넘는 분량은 초과(OVERFLOW) 로 제거.
// 개념이 연결되지 않은 문항(conceptIndex null)은 초과를 재지 않는다(연결 오류는 관측 대상). 생성 순서를 유지한다.
class QuizSelectionTest {

    private static final Violation JUDGE = new Violation(QuizRule.A5, Source.JUDGE, "보기 3도 정답 가능");

    @Test
    void 위반이_있는_문항은_사유와_함께_제거된다() {
        List<Decision> decisions = QuizSelection.select(
                List.of(new Item(1, List.of()), new Item(1, List.of(JUDGE))), 3);
        assertThat(decisions.get(0).removed()).isFalse();
        assertThat(decisions.get(1).removed()).isTrue();
        assertThat(decisions.get(1).overflow()).isFalse();
        assertThat(decisions.get(1).violations()).containsExactly(JUDGE);
    }

    @Test
    void 개념당_유지_수를_넘는_문항은_초과로_제거되고_앞선_문항이_남는다() {
        List<Decision> decisions = QuizSelection.select(
                List.of(new Item(1, List.of()), new Item(1, List.of(JUDGE)), new Item(1, List.of()),
                        new Item(1, List.of()), new Item(2, List.of())), 2);
        assertThat(decisions.stream().map(Decision::removed).toList()).containsExactly(false, true, false, true, false);
        Decision overflow = decisions.get(3);
        assertThat(overflow.overflow()).isTrue();
        assertThat(overflow.violations()).hasSize(1);
        assertThat(overflow.violations().get(0).rule()).isEqualTo(QuizRule.OVERFLOW);
        assertThat(overflow.violations().get(0).source()).isEqualTo(Source.CODE);
    }

    @Test
    void 개념이_연결되지_않은_문항은_초과를_재지_않는다() {
        List<Decision> decisions = QuizSelection.select(
                List.of(new Item(null, List.of()), new Item(null, List.of()), new Item(null, List.of())), 1);
        assertThat(decisions).allMatch(d -> !d.removed());
    }

    @Test
    void 결정은_입력_순서와_인덱스를_보존한다() {
        List<Decision> decisions = QuizSelection.select(
                List.of(new Item(2, List.of()), new Item(1, List.of())), 3);
        assertThat(decisions.stream().map(Decision::index).toList()).containsExactly(0, 1);
    }
}
