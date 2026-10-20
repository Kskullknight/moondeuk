package kr.moondeuk.api.review.workbench.application.concept;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import kr.moondeuk.api.review.generation.application.dto.LlmCallRecord;
import kr.moondeuk.api.review.quiz.domain.QuizCommand;
import kr.moondeuk.api.review.workbench.application.concept.ConceptQuizGenerator.Call;
import kr.moondeuk.api.review.workbench.application.concept.ConceptQuizGenerator.ConceptQuizResult;
import kr.moondeuk.api.review.workbench.application.concept.ConceptQuizGenerator.Generation;
import kr.moondeuk.api.review.workbench.application.concept.ConceptQuizVerifier.Verification;
import kr.moondeuk.api.review.workbench.application.concept.ConceptQuizVerifier.VerifyOutcome;
import kr.moondeuk.api.review.generation.domain.sentence.ConceptPlan;
import kr.moondeuk.api.review.generation.domain.sentence.ConceptPlan.Concept;
import kr.moondeuk.api.review.generation.domain.sentence.ConceptPlan.ConceptGroup;
import kr.moondeuk.api.review.generation.domain.sentence.ConceptPlan.LinkError;
import kr.moondeuk.api.review.generation.domain.sentence.FragmentSplitter.Fragment;
import kr.moondeuk.api.review.generation.domain.sentence.FragmentSplitter.Unit;
import kr.moondeuk.api.review.workbench.domain.PipelineResult;
import kr.moondeuk.api.review.workbench.domain.QuizRule;
import kr.moondeuk.api.review.workbench.domain.QuizSelection.Decision;
import kr.moondeuk.api.review.workbench.domain.Violation;
import kr.moondeuk.api.review.workbench.domain.Violation.Source;

// 개념 파이프라인 결과 조립 — 판정 결과를 받아 유지 문항만 quizzes 로, 제거 문항은 meta.removedQuizzes 에 전문·사유로,
// 집계는 meta.verify 에. 커버리지·정답 중복 같은 기존 관측은 유지 문항 기준
class ConceptResultsTest {

    private static final List<Fragment> FRAGMENTS = List.of(
            new Fragment(0, 0, null, "프로세스 설명"), new Fragment(1, 1, null, "스레드 설명"));
    private static final ConceptPlan PLAN = new ConceptPlan(
            List.of(new Concept(1, "프로세스", "d1", List.of(0), 1, List.of()),
                    new Concept(2, "스레드", "d2", List.of(1), 2, List.of())),
            List.of(new ConceptGroup(1, List.of(0), List.of(1)), new ConceptGroup(2, List.of(1), List.of(2))));

    private static ConceptQuizResult quiz(String question, String answer, Integer concept, int group, int call) {
        return new ConceptQuizResult(new QuizCommand(question, answer, List.of(answer, "b", "c", "d")), concept, group,
                concept == null ? LinkError.MISSING : null, false, false, call);
    }

    @Test
    void 제거_문항은_quizzes_에서_빠지고_meta_에_전문과_사유로_남으며_집계가_붙는다() {
        Generation generation = new Generation(
                List.of(quiz("q1", "a1", 1, 1, 0), quiz("q2", "a2", 1, 1, 0), quiz("q3", "a3", 1, 1, 0),
                        quiz("q4", "a4", null, 2, 1)),
                List.of(new LlmCallRecord("generate", 1, "gen", 10, 5, 1)), List.of(),
                List.of(new Call(1, List.of(1), "원문1"), new Call(2, List.of(2), "원문2")));
        Violation judge = new Violation(QuizRule.A5, Source.JUDGE, "보기 3도 정답");
        Violation code = new Violation(QuizRule.Q1, Source.CODE, "질문 60자");
        // 같은 규칙을 코드·판정이 둘 다 잡아도 문항 단위로는 한 번만 센다
        Violation codeA5 = new Violation(QuizRule.A5, Source.CODE, "중복 보기");
        Verification verification = new Verification(true, 2, "judge", List.of(
                new Decision(0, false, false, List.of()),
                new Decision(1, true, false, List.of(code, judge, codeA5)),
                new Decision(2, true, true, List.of(new Violation(QuizRule.OVERFLOW, Source.CODE, "초과"))),
                new Decision(3, false, false, List.of())),
                List.of(new LlmCallRecord("verify", 1, "judge", 20, 4, 2)),
                List.of(new VerifyOutcome(0, 1, List.of(1), 3, 3, null), new VerifyOutcome(1, 2, List.of(2), 1, 0, "verdicts 0/1")));

        PipelineResult result = ConceptResults.build(FRAGMENTS, PLAN, generation, verification, List.of(), "목표",
                Unit.PARAGRAPH, 1, Map.of());

        assertThat(result.quizzes()).extracting(PipelineResult.GeneratedQuiz::question).containsExactly("q1", "q4");
        assertThat(result.steps()).extracting(LlmCallRecord::kind).containsExactly("generate", "verify");
        assertThat(result.meta().get("generatedQuizCount")).isEqualTo(4);

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> removed = (List<Map<String, Object>>) result.meta().get("removedQuizzes");
        assertThat(removed).hasSize(2);
        assertThat(removed.get(0)).containsEntry("index", 1).containsEntry("question", "q2").containsEntry("answer", "a2")
                .containsEntry("conceptIndex", 1).containsEntry("group", 1).containsEntry("overflow", false)
                .containsEntry("negative", false);
        assertThat(removed.get(0).get("choices")).isEqualTo(List.of("a2", "b", "c", "d"));
        assertThat(removed.get(0).get("violations")).isEqualTo(List.of(
                Map.of("rule", "Q1", "source", "CODE", "reason", "질문 60자"),
                Map.of("rule", "A5", "source", "JUDGE", "reason", "보기 3도 정답"),
                Map.of("rule", "A5", "source", "CODE", "reason", "중복 보기")));
        assertThat(removed.get(1)).containsEntry("index", 2).containsEntry("overflow", true);

        @SuppressWarnings("unchecked")
        Map<String, Object> verify = (Map<String, Object>) result.meta().get("verify");
        assertThat(verify).containsEntry("enabled", true).containsEntry("overgenerate", 2).containsEntry("model", "judge")
                .containsEntry("generated", 4).containsEntry("kept", 2).containsEntry("removedByRule", 1)
                .containsEntry("removedByOverflow", 1).containsEntry("codeViolations", 2).containsEntry("judgeViolations", 1);
        assertThat(verify.get("ruleCounts")).isEqualTo(Map.of("Q1", 1, "A5", 1));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> calls = (List<Map<String, Object>>) verify.get("calls");
        assertThat(calls).hasSize(2);
        assertThat(calls.get(1)).containsEntry("group", 2).containsEntry("quizzes", 1).containsEntry("verdicts", 0)
                .containsEntry("error", "verdicts 0/1");

        // 개념 항목: 생성·제거 수, quizCount 는 유지 기준. 커버리지도 유지 기준 — 개념 2 는 q4 가 연결 오류라 미출제
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> concepts = (List<Map<String, Object>>) result.meta().get("concepts");
        assertThat(concepts.get(0)).containsEntry("quizCount", 1).containsEntry("generatedCount", 3).containsEntry("removedCount", 2);
        assertThat(result.meta().get("coverage")).isEqualTo(Map.of("withQuiz", List.of(1), "without", List.of(2)));
        // 연결 오류는 유지 문항 인덱스 기준(q4 → 유지 목록의 1번)
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> linkErrors = (List<Map<String, Object>>) result.meta().get("linkErrors");
        assertThat(linkErrors).hasSize(1);
        assertThat(linkErrors.get(0)).containsEntry("quiz", 1);
    }

    @Test
    void 판정을_끄면_전부_유지되고_verify_메타는_꺼짐만_남긴다() {
        Generation generation = new Generation(List.of(quiz("q1", "a1", 1, 1, 0)), List.of(), List.of(),
                List.of(new Call(1, List.of(1), "원문1")));
        Verification verification = new Verification(false, 1, "gen",
                List.of(new Decision(0, false, false, List.of())), List.of(), List.of());

        PipelineResult result = ConceptResults.build(FRAGMENTS, PLAN, generation, verification, List.of(), "",
                Unit.PARAGRAPH, 3, Map.of());

        assertThat(result.quizzes()).hasSize(1);
        assertThat((List<?>) result.meta().get("removedQuizzes")).isEmpty();
        @SuppressWarnings("unchecked")
        Map<String, Object> verify = (Map<String, Object>) result.meta().get("verify");
        assertThat(verify).containsEntry("enabled", false).containsEntry("generated", 1).containsEntry("kept", 1);
    }
}
