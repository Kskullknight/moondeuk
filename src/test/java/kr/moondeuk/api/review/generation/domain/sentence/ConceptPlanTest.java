package kr.moondeuk.api.review.generation.domain.sentence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;

import org.junit.jupiter.api.Test;

import kr.moondeuk.api.review.generation.domain.sentence.ConceptPlan.Concept;
import kr.moondeuk.api.review.generation.domain.sentence.ConceptPlan.ConceptGroup;
import kr.moondeuk.api.review.generation.domain.sentence.ConceptPlan.LinkError;

// 개념 계획(개념 목록 + 생성 호출 단위 그룹)과 그 위의 관측 함수 — 커버리지·연결 오류·정답 중복
class ConceptPlanTest {

    private static final ConceptPlan PLAN = new ConceptPlan(
            List.of(new Concept(1, "프로세스", "실행 중인 프로그램", List.of(0, 1), 1, List.of()),
                    new Concept(2, "PCB", "프로세스 제어 블록", List.of(2, 5), 1, List.of(2, 4)),
                    new Concept(3, "스레드", "실행 흐름", List.of(6), 2, List.of())),
            List.of(new ConceptGroup(1, List.of(0, 1, 2, 5), List.of(1, 2)),
                    new ConceptGroup(2, List.of(6), List.of(3))));

    @Test
    void 번호로_개념과_그룹을_찾고_없는_번호는_거부한다() {
        assertThat(PLAN.concept(2).name()).isEqualTo("PCB");
        assertThat(PLAN.group(2).concepts()).containsExactly(3);
        assertThatThrownBy(() -> PLAN.concept(4)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> PLAN.group(0)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void 개념_번호는_1부터_빈틈없이_이어져야_한다() {
        assertThatThrownBy(() -> new ConceptPlan(
                List.of(new Concept(2, "a", "d", List.of(0), 1, List.of())),
                List.of(new ConceptGroup(1, List.of(0), List.of(2)))))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void 연결_오류는_그룹_담당이_아닌_개념과_빈_번호를_가른다() {
        assertThat(PLAN.linkError(1, 2)).isNull();
        assertThat(PLAN.linkError(1, 3)).isEqualTo(LinkError.OUT_OF_GROUP);
        assertThat(PLAN.linkError(2, null)).isEqualTo(LinkError.MISSING);
        assertThat(PLAN.linkError(2, 9)).isEqualTo(LinkError.UNKNOWN);
    }

    @Test
    void 커버리지는_문항이_붙은_개념과_안_붙은_개념을_나눈다() {
        ConceptPlan.Coverage coverage = PLAN.coverage(java.util.Arrays.asList(1, 1, 3, null, 9));

        assertThat(coverage.withQuiz()).containsExactly(1, 3);
        assertThat(coverage.without()).containsExactly(2);
    }

    @Test
    void 정답_중복은_공백_괄호_구두점을_무시해_같은_정답_문항을_묶는다() {
        List<List<Integer>> duplicates = ConceptPlan.answerDuplicates(List.of(
                "프로세스 제어 블록(PCB)", "fork()", "프로세스제어블록", "wait()", "fork ( )"));

        assertThat(duplicates).containsExactly(List.of(0, 2), List.of(1, 4));
    }

    @Test
    void 조각_인덱스를_청크_인덱스로_투영하면_중복_없이_오름차순이다() {
        List<FragmentSplitter.Fragment> fragments = List.of(
                new FragmentSplitter.Fragment(0, 0, null, "a"), new FragmentSplitter.Fragment(1, 0, null, "b"),
                new FragmentSplitter.Fragment(2, 1, null, "c"), new FragmentSplitter.Fragment(3, 3, null, "d"));

        assertThat(ConceptPlan.chunksOf(List.of(3, 0, 1), fragments)).containsExactly(0, 3);
    }
}
