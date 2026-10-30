package kr.moondeuk.api.review.workbench.application.concept;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import kr.moondeuk.api.review.generation.infrastructure.ai.LlmClient;
import kr.moondeuk.api.review.generation.infrastructure.ai.LlmConcurrencyLimiter;
import kr.moondeuk.api.review.generation.infrastructure.ai.LlmSchemas;
import kr.moondeuk.api.review.workbench.application.concept.ConceptMerger.Merged;
import kr.moondeuk.api.review.workbench.application.concept.ConceptPromptProvider.CandidateConcept;
import kr.moondeuk.api.review.generation.domain.sentence.ConceptPlan;
import kr.moondeuk.api.support.ConceptPrompts;

// 전역 개념 병합 — LLM 묶음 응답을 검증해 최종 ConceptPlan 을 만든다
class ConceptMergerTest {

    private final LlmClient llmClient = mock(LlmClient.class);
    private final ConceptMerger merger = new ConceptMerger(llmClient, ConceptPrompts.realProvider(),
            new LlmConcurrencyLimiter(4));

    // 구간 1: [1] PCB, [2] 문맥 교환 / 구간 2: [3] 프로세스 제어 블록, [4] 스레드 / 구간 3: [5] 멀티스레드
    private static final List<CandidateConcept> CANDIDATES = List.of(
            new CandidateConcept(1, "PCB", "제어 블록", 1),
            new CandidateConcept(2, "문맥 교환", "문맥 저장·복구", 1),
            new CandidateConcept(3, "프로세스 제어 블록", "PCB 자료구조", 2),
            new CandidateConcept(4, "스레드", "실행 흐름", 2),
            new CandidateConcept(5, "멀티스레드", "여러 스레드", 3));
    private static final List<List<Integer>> GROUP_FRAGMENTS = List.of(List.of(0, 1), List.of(2, 3), List.of(4));

    @Test
    void 같은_개념은_하나로_묶고_빠진_후보는_홀로_개념이_되며_순서는_첫_번호_순이다() {
        when(llmClient.completeStructured(eq("m"), anyString(), anyString(), eq("concept_merge"),
                eq(LlmSchemas.CONCEPT_MERGE_SCHEMA), anyInt()))
                .thenReturn("""
                        {"groups":[{"name":"스레드","definition":"실행 흐름","members":[4]},
                                   {"name":"프로세스 제어 블록(PCB)","definition":"관리 자료구조","members":[3,1,99,3]}]}
                        """);

        Merged merged = merger.merge(CANDIDATES, GROUP_FRAGMENTS, "m");
        ConceptPlan plan = merged.plan();

        // [1,3] 병합 → 1번, 2 문맥 교환 → 2번, 4 스레드 → 3번, 5 멀티스레드(응답에 없음) → 4번
        assertThat(plan.concepts()).extracting(ConceptPlan.Concept::name)
                .containsExactly("프로세스 제어 블록(PCB)", "문맥 교환", "스레드", "멀티스레드");
        assertThat(plan.concept(1).mergedFrom()).containsExactly(1, 3);
        assertThat(plan.concept(1).fragments()).containsExactly(0, 1, 2, 3);
        assertThat(plan.concept(1).group()).isEqualTo(1);  // 후보 수 동률(1:1) → 앞 구간
        assertThat(plan.concept(4).mergedFrom()).isEmpty();
        assertThat(plan.group(1).concepts()).containsExactly(1, 2);
        assertThat(plan.group(2).concepts()).containsExactly(3);
        assertThat(plan.group(3).concepts()).containsExactly(4);
        assertThat(merged.ignoredMembers()).containsExactly(99, 3);
        assertThat(merged.call().kind()).isEqualTo("merge");
    }

    @Test
    void 후보가_하나면_호출_없이_그대로_개념이_된다() {
        Merged merged = merger.merge(List.of(new CandidateConcept(1, "PCB", "d", 1)), List.of(List.of(0)), "m");

        verify(llmClient, never()).completeStructured(anyString(), anyString(), anyString(), anyString(), anyString(),
                anyInt());
        assertThat(merged.call()).isNull();
        assertThat(merged.plan().concepts()).hasSize(1);
        assertThat(merged.plan().group(1).concepts()).containsExactly(1);
    }

    @Test
    void 병합_프롬프트는_후보를_번호_개념명_정의_구간_순으로_나열한다() {
        when(llmClient.completeStructured(anyString(), anyString(), anyString(), anyString(), anyString(), anyInt()))
                .thenReturn("{\"groups\":[]}");

        merger.merge(CANDIDATES, GROUP_FRAGMENTS, "m");

        ArgumentCaptor<String> prompt = ArgumentCaptor.forClass(String.class);
        verify(llmClient).completeStructured(eq("m"), anyString(), prompt.capture(), eq("concept_merge"),
                eq(LlmSchemas.CONCEPT_MERGE_SCHEMA), eq(ConceptMerger.MAX_OUTPUT_TOKENS));
        assertThat(prompt.getValue()).contains("[1] PCB: 제어 블록 (구간 1)").contains("[5] 멀티스레드: 여러 스레드 (구간 3)");
    }
}
