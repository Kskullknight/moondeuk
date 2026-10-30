package kr.moondeuk.api.review.workbench.application.concept;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.core.task.SyncTaskExecutor;

import kr.moondeuk.api.review.generation.infrastructure.ai.LlmClient;
import kr.moondeuk.api.review.generation.infrastructure.ai.LlmConcurrencyLimiter;
import kr.moondeuk.api.review.generation.infrastructure.ai.LlmSchemas;
import kr.moondeuk.api.review.workbench.application.concept.ConceptQuizGenerator.Call;
import kr.moondeuk.api.review.workbench.application.concept.ConceptQuizGenerator.ConceptQuizResult;
import kr.moondeuk.api.review.workbench.application.concept.ConceptQuizGenerator.Generation;
import kr.moondeuk.api.review.generation.domain.sentence.ConceptPlan;
import kr.moondeuk.api.review.generation.domain.sentence.ConceptPlan.Concept;
import kr.moondeuk.api.review.generation.domain.sentence.ConceptPlan.ConceptGroup;
import kr.moondeuk.api.review.generation.domain.sentence.ConceptPlan.LinkError;
import kr.moondeuk.api.review.generation.domain.sentence.FragmentSplitter.Fragment;
import kr.moondeuk.api.support.ConceptPrompts;

// 담당 개념 생성 — 그룹별 한 호출, conceptIndex 검증(버리지 않고 표시), 개념당 N 초과는 overflow, 정제는 운영 규칙
class ConceptQuizGeneratorTest {

    private static final String Q = "{\"conceptIndex\":%d,\"question\":\"%s\",\"answer\":\"%s\",\"choices\":[\"%s\",\"b\",\"c\",\"d\"]}";

    private final LlmClient llmClient = mock(LlmClient.class);

    private static final List<Fragment> FRAGMENTS = List.of(
            new Fragment(0, 0, null, "프로세스 설명"), new Fragment(1, 0, null, "PCB 설명"),
            new Fragment(2, 1, null, "스레드 설명"));
    // 그룹 1: 개념 1(프로세스)·2(PCB) / 그룹 2: 개념 3(스레드)
    private static final ConceptPlan PLAN = new ConceptPlan(
            List.of(new Concept(1, "프로세스", "d1", List.of(0), 1, List.of()),
                    new Concept(2, "PCB", "d2", List.of(1), 1, List.of()),
                    new Concept(3, "스레드", "d3", List.of(2), 2, List.of())),
            List.of(new ConceptGroup(1, List.of(0, 1), List.of(1, 2)), new ConceptGroup(2, List.of(2), List.of(3))));

    private ConceptQuizGenerator generator(int maxInputTokens) {
        return new ConceptQuizGenerator(llmClient, ConceptPrompts.realProvider(), new SyncTaskExecutor(),
                new LlmConcurrencyLimiter(4), maxInputTokens);
    }

    @Test
    void 그룹마다_한_번_호출하고_문항의_개념_번호를_검증해_연결_오류와_초과를_표시한다() {
        when(llmClient.completeStructured(eq("m"), anyString(), argThat(p -> p != null && p.contains("[1] 프로세스")),
                eq("quizzes_with_concept"), eq(LlmSchemas.QUIZZES_WITH_CONCEPT_SCHEMA), anyInt()))
                .thenReturn("{\"quizzes\":[" + String.join(",",
                        Q.formatted(1, "q1", "a1", "a1"),
                        Q.formatted(1, "q2", "a2", "a2"),
                        Q.formatted(3, "q3", "a3", "a3"),          // 그룹 1 담당 아님 → OUT_OF_GROUP
                        "{\"question\":\"q4\",\"answer\":\"a4\",\"choices\":[\"a4\",\"b\",\"c\",\"d\"]}",  // 번호 없음 → MISSING
                        Q.formatted(2, "q5", "a5", "a5")) + "]}");
        when(llmClient.completeStructured(eq("m"), anyString(), argThat(p -> p != null && p.contains("[3] 스레드")),
                eq("quizzes_with_concept"), eq(LlmSchemas.QUIZZES_WITH_CONCEPT_SCHEMA), anyInt()))
                .thenReturn("{\"quizzes\":[" + Q.formatted(3, "q6", "a6", "a6") + "," + Q.formatted(3, "q7", "a7", "a7") + "]}");

        Generation generation = generator(100_000).generate(FRAGMENTS, PLAN, 1, "m");

        assertThat(generation.quizzes()).hasSize(7);
        assertThat(generation.quizzes()).extracting(ConceptQuizResult::linkError)
                .containsExactly(null, null, LinkError.OUT_OF_GROUP, LinkError.MISSING, null, null, null);
        // 개념당 1문항 지시 → 개념 1 의 둘째(q2), 개념 3 의 둘째(q7)가 overflow. 연결 오류 문항은 개념 수에 안 센다
        assertThat(generation.quizzes()).extracting(ConceptQuizResult::overflow)
                .containsExactly(false, true, false, false, false, false, true);
        assertThat(generation.quizzes()).extracting(ConceptQuizResult::group).containsExactly(1, 1, 1, 1, 1, 2, 2);
        assertThat(generation.calls()).extracting(c -> c.segment()).containsExactly(1, 2);
        // 판정 단계가 같은 원문·담당 개념으로 다시 묻도록 호출 계획을 보존하고, 문항마다 어느 호출에서 나왔는지 남긴다
        assertThat(generation.plannedCalls()).extracting(Call::group).containsExactly(1, 2);
        assertThat(generation.plannedCalls().get(0).markdown()).contains("프로세스 설명").contains("PCB 설명");
        assertThat(generation.quizzes()).extracting(ConceptQuizResult::call).containsExactly(0, 0, 0, 0, 0, 1, 1);
        assertThat(generation.outcomes()).extracting(o -> o.concepts()).containsExactly(List.of(1, 2), List.of(3));
    }

    @Test
    void 거절_문항과_구조_불량_문항은_버리고_dropped_로_센다() {
        when(llmClient.completeStructured(anyString(), anyString(), anyString(), anyString(), anyString(), anyInt()))
                .thenReturn("{\"quizzes\":["
                        + Q.formatted(3, "q1", "a1", "a1") + ","
                        + "{\"conceptIndex\":3,\"question\":\"q2\",\"answer\":\"zzz\",\"choices\":[\"a\",\"b\",\"c\",\"d\"]},"
                        + "{\"conceptIndex\":3,\"question\":\"q3\",\"answer\":\"a\",\"choices\":[\"a\",\"b\"]}"
                        + "]}");
        ConceptPlan single = new ConceptPlan(List.of(new Concept(1, "스레드", "d", List.of(2), 1, List.of())),
                List.of(new ConceptGroup(1, List.of(2), List.of(1))));

        Generation generation = generator(100_000).generate(FRAGMENTS, single, 3, "m");

        assertThat(generation.quizzes()).hasSize(1);
        assertThat(generation.outcomes().get(0).returned()).isEqualTo(3);
        assertThat(generation.outcomes().get(0).dropped()).isEqualTo(2);
    }

    @Test
    void 응답_JSON_이_깨지면_그_호출만_빈_결과와_사유로_남기고_나머지는_진행한다() {
        when(llmClient.completeStructured(eq("m"), anyString(), argThat(p -> p != null && p.contains("[1] 프로세스")),
                anyString(), anyString(), anyInt())).thenReturn("{\"quizzes\":[");
        when(llmClient.completeStructured(eq("m"), anyString(), argThat(p -> p != null && p.contains("[3] 스레드")),
                anyString(), anyString(), anyInt())).thenReturn("{\"quizzes\":[" + Q.formatted(3, "q", "a", "a") + "]}");

        Generation generation = generator(100_000).generate(FRAGMENTS, PLAN, 3, "m");

        assertThat(generation.quizzes()).hasSize(1);
        assertThat(generation.outcomes().get(0).error()).contains("QuizJsonParseException");
        assertThat(generation.outcomes().get(1).error()).isNull();
    }

    @Test
    void 그룹_원문이_토큰_마진을_넘으면_개념마다_자기_조각만으로_호출을_나눈다() {
        // 마진 1 토큰 → 그룹 1(두 조각)은 넘침 → 개념 1·2 각각 호출, 그룹 2 는 조각 하나라도 넘치므로 개념 3 단독 호출
        List<Call> calls = generator(1).planCalls(FRAGMENTS, PLAN);

        assertThat(calls).extracting(Call::concepts).containsExactly(List.of(1), List.of(2), List.of(3));
        assertThat(calls.get(1).markdown()).isEqualTo("PCB 설명");
    }

    @Test
    void 생성_프롬프트_버전_v5_는_실험_시스템_프롬프트를_쓰고_모르는_버전은_거부한다() {
        when(llmClient.completeStructured(anyString(), anyString(), anyString(), anyString(), anyString(), anyInt()))
                .thenReturn("{\"quizzes\":[]}");
        ConceptPlan single = new ConceptPlan(List.of(new Concept(1, "스레드", "d", List.of(2), 1, List.of())),
                List.of(new ConceptGroup(1, List.of(2), List.of(1))));

        generator(100_000).generate(FRAGMENTS, single, 3, "m", "v5");

        verify(llmClient).completeStructured(eq("m"), argThat(s -> s != null && s.startsWith("당신은 학습 자료를 복습용 퀴즈로 바꾸는 출제자다")),
                anyString(), eq("quizzes_with_concept"), anyString(), anyInt());
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> generator(100_000).generate(FRAGMENTS, single, 3, "m", "v9"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void 개념이_없는_그룹은_호출하지_않고_출력_상한은_개념_수와_문항_수에_비례한다() {
        ConceptPlan plan = new ConceptPlan(
                List.of(new Concept(1, "프로세스", "d", List.of(0), 1, List.of())),
                List.of(new ConceptGroup(1, List.of(0, 1), List.of(1)), new ConceptGroup(2, List.of(2), List.of())));
        when(llmClient.completeStructured(anyString(), anyString(), anyString(), anyString(), anyString(), anyInt()))
                .thenReturn("{\"quizzes\":[]}");

        generator(100_000).generate(FRAGMENTS, plan, 3, "m");

        verify(llmClient).completeStructured(eq("m"), anyString(), anyString(), eq("quizzes_with_concept"),
                eq(LlmSchemas.QUIZZES_WITH_CONCEPT_SCHEMA),
                eq(ConceptQuizGenerator.OUTPUT_TOKENS_BASE + ConceptQuizGenerator.OUTPUT_TOKENS_PER_QUIZ * 3));
    }
}
