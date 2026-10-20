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
import kr.moondeuk.api.review.workbench.application.concept.ConceptPromptProvider.CandidateConcept;
import kr.moondeuk.api.review.workbench.application.concept.GroupConceptExtractor.Extraction;
import kr.moondeuk.api.review.generation.domain.sentence.FragmentSplitter.Fragment;
import kr.moondeuk.api.support.ConceptPrompts;

// 구간별 개념 추출 — 구간마다 지식 노드 추출 호출(CONCEPT_NODE_SCHEMA)을 돌려 병합 전 후보를 구간 순으로 번호 매긴다
class GroupConceptExtractorTest {

    private final LlmClient llmClient = mock(LlmClient.class);
    private final GroupConceptExtractor extractor = new GroupConceptExtractor(llmClient,
            ConceptPrompts.realProvider(), new SyncTaskExecutor(), new LlmConcurrencyLimiter(4));

    private static final List<Fragment> FRAGMENTS = List.of(
            new Fragment(0, 0, null, "프로세스 설명"), new Fragment(1, 0, null, "PCB 설명"),
            new Fragment(2, 1, null, "스레드 설명"));

    @Test
    void 구간마다_호출해_노드를_구간_순으로_번호_매기고_제목_없는_노드는_버린다() {
        when(llmClient.completeStructured(eq("m"), anyString(), argThat(p -> p != null && p.contains("프로세스 설명")),
                eq(GroupConceptExtractor.SCHEMA_NAME), eq(LlmSchemas.CONCEPT_NODE_SCHEMA), anyInt()))
                .thenReturn("""
                        {"nodes":[
                          {"title":"프로세스 상태 전이","summary":"프로세스는 준비·실행·대기 상태를 오간다.",
                           "key_mechanisms":["스케줄러가 준비→실행으로 디스패치한다"],"trade_offs":["대기는 I/O 완료를 기다리는 상태로 준비와 다르다"]},
                          {"title":"","summary":"제목 없음","key_mechanisms":[],"trade_offs":[]}
                        ]}
                        """);
        when(llmClient.completeStructured(eq("m"), anyString(), argThat(p -> p != null && p.contains("스레드 설명")),
                eq(GroupConceptExtractor.SCHEMA_NAME), eq(LlmSchemas.CONCEPT_NODE_SCHEMA), anyInt()))
                .thenReturn("""
                        {"nodes":[{"title":"스레드와 프로세스의 자원 공유","summary":"스레드는 주소 공간을 공유한다.","key_mechanisms":[],"trade_offs":[]}]}
                        """);

        Extraction extraction = extractor.extractAll(FRAGMENTS, List.of(List.of(1, 0), List.of(2)), "m", 3);

        assertThat(extraction.candidates()).containsExactly(
                new CandidateConcept(1, "프로세스 상태 전이",
                        "프로세스는 준비·실행·대기 상태를 오간다. | 메커니즘: 스케줄러가 준비→실행으로 디스패치한다"
                                + " | 조건·트레이드오프: 대기는 I/O 완료를 기다리는 상태로 준비와 다르다", 1),
                new CandidateConcept(2, "스레드와 프로세스의 자원 공유", "스레드는 주소 공간을 공유한다.", 2));
        assertThat(extraction.goals()).containsExactly("", "");
        assertThat(extraction.calls()).extracting(c -> c.segment()).containsExactly(1, 2);
        assertThat(extraction.calls()).allSatisfy(c -> assertThat(c.kind()).isEqualTo("extract"));
    }

    @Test
    void 구간_원문은_조각_인덱스_오름차순으로_이어_붙이고_상한을_프롬프트에_넣고_지식_노드_시스템_프롬프트를_쓴다() {
        when(llmClient.completeStructured(eq("m"), anyString(), anyString(), anyString(), anyString(), anyInt()))
                .thenReturn("{\"nodes\":[]}");

        extractor.extractAll(FRAGMENTS, List.of(List.of(1, 0)), "m", 2);

        verify(llmClient).completeStructured(eq("m"), argThat(s -> s.contains("지식 노드") && s.contains("단일 명사")),
                argThat(p -> p.contains("프로세스 설명\n\nPCB 설명") && p.contains("최대 2개")),
                eq(GroupConceptExtractor.SCHEMA_NAME), eq(LlmSchemas.CONCEPT_NODE_SCHEMA),
                eq(GroupConceptExtractor.OUTPUT_TOKENS_BASE + GroupConceptExtractor.OUTPUT_TOKENS_PER_NODE * 2));
        assertThat(GroupConceptExtractor.joinFragments(FRAGMENTS, List.of(2, 0))).isEqualTo("프로세스 설명\n\n스레드 설명");
    }

    @Test
    void 한_구간의_응답이_깨지면_그_구간만_빈_결과로_두고_다른_구간은_살린다() {
        when(llmClient.completeStructured(eq("m"), anyString(), argThat(p -> p != null && p.contains("프로세스 설명")),
                anyString(), anyString(), anyInt())).thenReturn("not json");
        when(llmClient.completeStructured(eq("m"), anyString(), argThat(p -> p != null && p.contains("스레드 설명")),
                anyString(), anyString(), anyInt()))
                .thenReturn("{\"nodes\":[{\"title\":\"스레드 모델\",\"summary\":\"s\",\"key_mechanisms\":[],\"trade_offs\":[]}]}");

        Extraction extraction = extractor.extractAll(FRAGMENTS, List.of(List.of(0, 1), List.of(2)), "m", 3);

        assertThat(extraction.candidates()).containsExactly(new CandidateConcept(1, "스레드 모델", "s", 2));
        assertThat(extraction.calls()).hasSize(2);
    }
}
