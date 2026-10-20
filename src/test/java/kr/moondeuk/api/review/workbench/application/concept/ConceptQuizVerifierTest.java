package kr.moondeuk.api.review.workbench.application.concept;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.core.task.SyncTaskExecutor;

import kr.moondeuk.api.review.generation.application.dto.LlmCallRecord;
import kr.moondeuk.api.review.generation.infrastructure.ai.LlmClient;
import kr.moondeuk.api.review.generation.infrastructure.ai.LlmConcurrencyLimiter;
import kr.moondeuk.api.review.generation.infrastructure.ai.LlmSchemas;
import kr.moondeuk.api.review.quiz.domain.QuizCommand;
import kr.moondeuk.api.review.workbench.application.concept.ConceptQuizGenerator.Call;
import kr.moondeuk.api.review.workbench.application.concept.ConceptQuizGenerator.CallOutcome;
import kr.moondeuk.api.review.workbench.application.concept.ConceptQuizGenerator.ConceptQuizResult;
import kr.moondeuk.api.review.workbench.application.concept.ConceptQuizGenerator.Generation;
import kr.moondeuk.api.review.workbench.application.concept.ConceptQuizVerifier.Verification;
import kr.moondeuk.api.review.generation.domain.sentence.ConceptPlan;
import kr.moondeuk.api.review.generation.domain.sentence.ConceptPlan.Concept;
import kr.moondeuk.api.review.generation.domain.sentence.ConceptPlan.ConceptGroup;
import kr.moondeuk.api.review.generation.domain.sentence.ConceptPlan.LinkError;
import kr.moondeuk.api.review.generation.domain.sentence.FragmentSplitter.Unit;
import kr.moondeuk.api.review.workbench.domain.QuizRule;
import kr.moondeuk.api.review.workbench.domain.QuizSelection.Decision;
import kr.moondeuk.api.review.workbench.domain.Violation.Source;
import kr.moondeuk.api.support.ConceptPrompts;

// 과생성 문항의 판정·제거 — 생성 호출마다 판정 호출 1회(같은 원문·담당 개념), 코드 검사 + 판정 위반을 합쳐 제거하고
// 개념당 유지 수를 넘는 분량은 초과로 제거. 판정 응답이 비거나 깨지면 그 호출은 fail-open(아무도 안 지움) + error 기록.
class ConceptQuizVerifierTest {

    private final LlmClient llmClient = mock(LlmClient.class);
    private final ConceptQuizVerifier verifier = new ConceptQuizVerifier(llmClient, ConceptPrompts.realProvider(),
            new SyncTaskExecutor(), new LlmConcurrencyLimiter(4));

    private static final ConceptPlan PLAN = new ConceptPlan(
            List.of(new Concept(1, "프로세스", "d1", List.of(0), 1, List.of()),
                    new Concept(2, "스레드", "d2", List.of(1), 2, List.of())),
            List.of(new ConceptGroup(1, List.of(0), List.of(1)), new ConceptGroup(2, List.of(1), List.of(2))));

    private static ConceptQuizResult quiz(String question, Integer concept, int group, int call) {
        return new ConceptQuizResult(new QuizCommand(question, "a", List.of("a", "b", "c", "d")), concept, group,
                concept == null ? LinkError.MISSING : null, false, false, call);
    }

    private static Generation generation(List<ConceptQuizResult> quizzes, Call... calls) {
        return new Generation(quizzes, List.of(), List.of(), List.of(calls));
    }

    private static ConceptOptions options(int perConcept, boolean verify) {
        return new ConceptOptions(Unit.PARAGRAPH, 80, perConcept, 3, "v5", 2, verify);
    }

    @Test
    void 생성_호출마다_같은_원문으로_판정하고_위반_문항과_초과_문항을_제거한다() {
        Generation generation = generation(List.of(
                quiz("q1", 1, 1, 0), quiz("q2", 1, 1, 0), quiz("q3", 1, 1, 0),
                quiz("q4", 2, 2, 1)),
                new Call(1, List.of(1), "프로세스 원문"), new Call(2, List.of(2), "스레드 원문"));
        when(llmClient.completeStructured(eq("judge"), anyString(), argThat(p -> p != null && p.contains("프로세스 원문")),
                eq("quiz_verdicts"), eq(LlmSchemas.QUIZ_VERDICTS_SCHEMA), anyInt()))
                .thenReturn("{\"verdicts\":[{\"quiz\":1,\"violations\":[]},{\"quiz\":2,\"violations\":[{\"rule\":\"A5\",\"reason\":\"보기 3도 정답\"}]},{\"quiz\":3,\"violations\":[]}]}");
        when(llmClient.completeStructured(eq("judge"), anyString(), argThat(p -> p != null && p.contains("스레드 원문")),
                eq("quiz_verdicts"), eq(LlmSchemas.QUIZ_VERDICTS_SCHEMA), anyInt()))
                .thenReturn("{\"verdicts\":[{\"quiz\":1,\"violations\":[]}]}");

        Verification verification = verifier.verify(PLAN, generation, options(1, true), "judge");

        assertThat(verification.enabled()).isTrue();
        assertThat(verification.decisions()).extracting(Decision::removed).containsExactly(false, true, true, false);
        assertThat(verification.decisions().get(1).violations().get(0).rule()).isEqualTo(QuizRule.A5);
        assertThat(verification.decisions().get(1).violations().get(0).source()).isEqualTo(Source.JUDGE);
        assertThat(verification.decisions().get(2).overflow()).isTrue();
        assertThat(verification.calls()).extracting(LlmCallRecord::kind).containsExactly("verify", "verify");
        assertThat(verification.calls()).extracting(LlmCallRecord::segment).containsExactly(1, 2);
        assertThat(verification.outcomes()).extracting(o -> o.verdicts()).containsExactly(3, 1);
        assertThat(verification.outcomes()).extracting(o -> o.error()).containsExactly(null, null);
    }

    @Test
    void 코드_검사_위반은_판정이_통과시켜도_제거되고_둘_다_사유로_남는다() {
        Generation generation = generation(List.of(quiz("다음 중 " + "가".repeat(60), 1, 1, 0)),
                new Call(1, List.of(1), "원문"));
        when(llmClient.completeStructured(anyString(), anyString(), anyString(), anyString(), anyString(), anyInt()))
                .thenReturn("{\"verdicts\":[{\"quiz\":1,\"violations\":[{\"rule\":\"Q2\",\"reason\":\"전제형\"}]}]}");

        Verification verification = verifier.verify(PLAN, generation, options(3, true), "judge");

        Decision decision = verification.decisions().get(0);
        assertThat(decision.removed()).isTrue();
        assertThat(decision.violations()).extracting(v -> v.rule()).containsExactly(QuizRule.Q1, QuizRule.Q2, QuizRule.Q2);
        assertThat(decision.violations()).extracting(v -> v.source()).containsExactly(Source.CODE, Source.CODE, Source.JUDGE);
    }

    @Test
    void 판정_응답이_비거나_깨지면_그_호출은_아무도_지우지_않고_사유를_남긴다() {
        Generation generation = generation(List.of(quiz("q1", 1, 1, 0), quiz("q2", 2, 2, 1)),
                new Call(1, List.of(1), "프로세스 원문"), new Call(2, List.of(2), "스레드 원문"));
        when(llmClient.completeStructured(anyString(), anyString(), argThat(p -> p != null && p.contains("프로세스 원문")),
                anyString(), anyString(), anyInt())).thenReturn("{}");
        when(llmClient.completeStructured(anyString(), anyString(), argThat(p -> p != null && p.contains("스레드 원문")),
                anyString(), anyString(), anyInt())).thenReturn("{\"verdicts\":[");

        Verification verification = verifier.verify(PLAN, generation, options(3, true), "judge");

        assertThat(verification.decisions()).extracting(Decision::removed).containsExactly(false, false);
        assertThat(verification.outcomes().get(0).error()).contains("verdicts 0/1");
        assertThat(verification.outcomes().get(1).error()).contains("QuizJsonParseException");
    }

    @Test
    void 판정이_일부_문항만_돌려주면_있는_판정은_적용하고_부분_응답을_사유로_남긴다() {
        Generation generation = generation(List.of(quiz("q1", 1, 1, 0), quiz("q2", 1, 1, 0)),
                new Call(1, List.of(1), "원문"));
        when(llmClient.completeStructured(anyString(), anyString(), anyString(), anyString(), anyString(), anyInt()))
                .thenReturn("{\"verdicts\":[{\"quiz\":2,\"violations\":[{\"rule\":\"A5\",\"reason\":\"x\"}]}]}");

        Verification verification = verifier.verify(PLAN, generation, options(3, true), "judge");

        assertThat(verification.decisions()).extracting(Decision::removed).containsExactly(false, true);
        assertThat(verification.outcomes().get(0).verdicts()).isEqualTo(1);
        assertThat(verification.outcomes().get(0).error()).contains("verdicts 1/2");
    }

    @Test
    void 판정_출력_상한은_추론_토큰_여유를_두고_문항_수에_비례한다() {
        Generation generation = generation(List.of(quiz("q1", 1, 1, 0), quiz("q2", 1, 1, 0)),
                new Call(1, List.of(1), "원문"));
        when(llmClient.completeStructured(anyString(), anyString(), anyString(), anyString(), anyString(), anyInt()))
                .thenReturn("{\"verdicts\":[]}");

        verifier.verify(PLAN, generation, options(3, true), "judge");

        // gpt-6-luna 는 reasoning 1,200~1,400 토큰을 출력 상한에서 먹는다(10/14 실측) — 기본 3,072 + 문항당 300
        assertThat(ConceptQuizVerifier.OUTPUT_TOKENS_BASE).isGreaterThanOrEqualTo(3072);
        verify(llmClient).completeStructured(eq("judge"), anyString(), anyString(), eq("quiz_verdicts"), anyString(),
                eq(ConceptQuizVerifier.OUTPUT_TOKENS_BASE + ConceptQuizVerifier.OUTPUT_TOKENS_PER_QUIZ * 2));
    }

    @Test
    void 판정을_끄면_호출도_제거도_없다() {
        Generation generation = generation(List.of(quiz("q1", 1, 1, 0), quiz("q2", 1, 1, 0)),
                new Call(1, List.of(1), "원문"));

        Verification verification = verifier.verify(PLAN, generation, options(1, false), "judge");

        assertThat(verification.enabled()).isFalse();
        assertThat(verification.decisions()).extracting(Decision::removed).containsExactly(false, false);
        assertThat(verification.calls()).isEmpty();
        verify(llmClient, never()).completeStructured(anyString(), anyString(), anyString(), anyString(), anyString(), anyInt());
    }

    @Test
    void 문항이_없는_호출은_판정하지_않는다() {
        Generation generation = generation(List.of(), new Call(1, List.of(1), "원문"));

        Verification verification = verifier.verify(PLAN, generation, options(1, true), "judge");

        assertThat(verification.calls()).isEmpty();
        assertThat(verification.outcomes()).isEmpty();
        verify(llmClient, never()).completeStructured(anyString(), anyString(), anyString(), anyString(), anyString(), anyInt());
    }
}
