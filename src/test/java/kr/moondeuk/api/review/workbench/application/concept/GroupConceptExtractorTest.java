package kr.moondeuk.api.review.workbench.application.concept;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.core.task.SyncTaskExecutor;

import kr.moondeuk.api.review.generation.application.dto.ConceptExtraction;
import kr.moondeuk.api.review.generation.infrastructure.ai.LlmClient;
import kr.moondeuk.api.review.generation.infrastructure.ai.LlmConcurrencyLimiter;
import kr.moondeuk.api.review.workbench.application.concept.ConceptPromptProvider.CandidateConcept;
import kr.moondeuk.api.review.workbench.application.concept.GroupConceptExtractor.Extraction;
import kr.moondeuk.api.review.workbench.domain.FragmentSplitter.Fragment;
import kr.moondeuk.api.support.ConceptPrompts;

// 구간별 개념 추출 — 구간마다 기존 개념 추출 호출을 돌려 병합 전 후보를 구간 순으로 번호 매긴다
class GroupConceptExtractorTest {

    private final LlmClient llmClient = mock(LlmClient.class);
    private final GroupConceptExtractor extractor = new GroupConceptExtractor(llmClient,
            ConceptPrompts.realProvider(), new SyncTaskExecutor(), new LlmConcurrencyLimiter(4));

    private static final List<Fragment> FRAGMENTS = List.of(
            new Fragment(0, 0, null, "프로세스 설명"), new Fragment(1, 0, null, "PCB 설명"),
            new Fragment(2, 1, null, "스레드 설명"));

    @Test
    void 구간마다_호출해_후보를_구간_순으로_번호_매기고_빈_항목과_이름_없는_항목은_버린다() {
        when(llmClient.extractConcepts(eq("m"), anyString(), argThat(p -> p != null && p.contains("프로세스 설명"))))
                .thenReturn(new ConceptExtraction("구간 1 주제", List.of("프로세스: 실행 중인 프로그램", " ", "PCB: 제어 블록")));
        when(llmClient.extractConcepts(eq("m"), anyString(), argThat(p -> p != null && p.contains("스레드 설명"))))
                .thenReturn(new ConceptExtraction("구간 2 주제", List.of("스레드: 실행 흐름", ": 정의만")));

        Extraction extraction = extractor.extractAll(FRAGMENTS, List.of(List.of(1, 0), List.of(2)), "m", 3);

        assertThat(extraction.candidates()).containsExactly(
                new CandidateConcept(1, "프로세스", "실행 중인 프로그램", 1),
                new CandidateConcept(2, "PCB", "제어 블록", 1),
                new CandidateConcept(3, "스레드", "실행 흐름", 2));
        assertThat(extraction.goals()).containsExactly("구간 1 주제", "구간 2 주제");
        assertThat(extraction.calls()).extracting(c -> c.segment()).containsExactly(1, 2);
        assertThat(extraction.calls()).allSatisfy(c -> assertThat(c.kind()).isEqualTo("extract"));
    }

    @Test
    void 구간_원문은_조각_인덱스_오름차순으로_이어_붙이고_상한을_프롬프트에_넣는다() {
        when(llmClient.extractConcepts(eq("m"), anyString(), anyString()))
                .thenReturn(new ConceptExtraction("", List.of()));

        extractor.extractAll(FRAGMENTS, List.of(List.of(1, 0)), "m", 2);

        org.mockito.Mockito.verify(llmClient).extractConcepts(eq("m"), anyString(),
                argThat(p -> p.contains("프로세스 설명\n\nPCB 설명") && p.contains("최대 2개")));
        assertThat(GroupConceptExtractor.joinFragments(FRAGMENTS, List.of(2, 0))).isEqualTo("프로세스 설명\n\n스레드 설명");
    }
}
