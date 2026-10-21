package kr.moondeuk.api.review.workbench.application.pipeline;

import static org.mockito.Mockito.verifyNoInteractions;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.core.task.SyncTaskExecutor;

import kr.moondeuk.api.review.generation.application.dto.LlmCallRecord;
import kr.moondeuk.api.review.generation.infrastructure.ai.EmbeddingClient;
import kr.moondeuk.api.review.generation.infrastructure.ai.splitter.chunk.Chunk;
import kr.moondeuk.api.review.generation.application.sentence.SentenceChunker;
import kr.moondeuk.api.review.generation.application.staged.ConceptStage;
import kr.moondeuk.api.review.generation.application.staged.FilterStage;
import kr.moondeuk.api.review.generation.application.staged.GenerateStage;
import kr.moondeuk.api.review.generation.application.staged.RouteStage;
import kr.moondeuk.api.review.generation.application.staged.StagedChunkRunner;
import kr.moondeuk.api.review.generation.application.staged.StagedPrompts;
import kr.moondeuk.api.review.workbench.domain.PipelineResult;
import kr.moondeuk.api.review.workbench.domain.PipelineResult.GeneratedQuiz;
import kr.moondeuk.api.review.workbench.domain.PipelineResult.Group;
import kr.moondeuk.api.review.generation.domain.staged.ChunkOutcome.Concept;
import kr.moondeuk.api.review.generation.domain.staged.ChunkOutcome.FilterVerdict;
import kr.moondeuk.api.support.StagedPromptsSupport;

// 슬롯용 단계 파이프라인 — 워크벤치 청크를 문장 청킹한 뒤 청크마다 개념 → 생성 → 필터(목)를 돌리고, 개념 실험과 같은
// PipelineResult·meta 계약(전역 개념 번호·conceptGroups·fragments·removedQuizzes·verify)으로 펼치는지 본다.
class StagedPipelineTest {

    private static final float[] X = {1f, 0f};
    private static final float[] Y = {0f, 1f};
    private static final LlmCallRecord CALL = new LlmCallRecord("x", 1, "m", 10, 5, 1L);
    // 원본 청크 2개 × 문장 2개 — 앞 둘(X)·뒤 둘(Y) 사이에서 의미가 바뀐다 → 청크 2개
    private static final List<Chunk> CHUNKS = List.of(
            Chunk.of("프로세스 설명 하나. 프로세스 설명 둘."), Chunk.of("스레드 설명 하나. 스레드 설명 둘."));

    private final EmbeddingClient embeddingClient = mock(EmbeddingClient.class);
    private final ConceptStage conceptStage = mock(ConceptStage.class);
    private final GenerateStage generateStage = mock(GenerateStage.class);
    private final FilterStage filterStage = mock(FilterStage.class);
    private final RouteStage routeStage = mock(RouteStage.class);
    private StagedPipeline pipeline;

    @BeforeEach
    void setUp() {
        pipeline = new StagedPipeline(new SentenceChunker(embeddingClient),
                new StagedChunkRunner(conceptStage, generateStage, filterStage, routeStage),
                StagedPromptsSupport.realDefaults(),
                new SyncTaskExecutor());
        when(embeddingClient.embedAll(anyList())).thenReturn(List.of(X, X, Y, Y));
    }

    private static PipelineContext context(Map<String, Object> options) {
        return new PipelineContext(() -> {
            throw new AssertionError("공유 임베딩은 쓰지 않는다");
        }, "s", "g", 30, options);
    }

    private static Map<String, Object> twoChunks() {
        // 50 백분위 임계 0 → 거리 1 인 경계만 컷 → 청크 2개. 문장 최소 1자(테스트 문장이 짧다)
        return Map.of("percentile", 50, "minFragmentChars", 1, "minChars", 1);
    }

    private static kr.moondeuk.api.review.generation.domain.staged.ChunkOutcome.GeneratedQuiz quiz(String q, Integer concept) {
        return new kr.moondeuk.api.review.generation.domain.staged.ChunkOutcome.GeneratedQuiz(q, "정답",
                List.of("정답", "오답1", "오답2", "오답3"), concept, false);
    }

    // 청크 1: 개념 2개(TCP·UDP) → 문항 3개(1·2 는 개념 1, 3 은 개념 2) → 2 는 필터 탈락.
    // 청크 2: 개념 1개 → 문항 2개(4 는 유지 상한 초과, 5 는 근거 미매칭)
    private void stubHappyPath() {
        when(conceptStage.run(anyString(), any(), anyString(), any(), eq(1))).thenReturn(new ConceptStage.Result(
                "제목1", "목표1", List.of(new Concept(1, "TCP", "연결형"), new Concept(2, "UDP", "비연결형")), CALL));
        when(conceptStage.run(anyString(), any(), anyString(), any(), eq(2))).thenReturn(new ConceptStage.Result(
                "제목2", "목표2", List.of(new Concept(1, "스레드", "실행 단위")), CALL));
        when(generateStage.run(anyString(), anyList(), any(), anyString(), anyInt(), eq(1))).thenReturn(
                new GenerateStage.Result(List.of(quiz("q1", 1), quiz("q2", 1), quiz("q3", 2)), 1, CALL));
        when(generateStage.run(anyString(), anyList(), any(), anyString(), anyInt(), eq(2))).thenReturn(
                new GenerateStage.Result(List.of(quiz("q4", 1), quiz("q5", 1)), 0, CALL));
        when(filterStage.run(anyString(), anyList(), anyList(), any(), anyString(), eq(1), any(), any(), any())).thenReturn(
                new FilterStage.Result(List.of(new FilterVerdict(1, true, "ok", 90), new FilterVerdict(2, false, "A5", 10),
                        new FilterVerdict(3, true, "ok", 80)), CALL));
        when(filterStage.run(anyString(), anyList(), anyList(), any(), anyString(), eq(2), any(), any(), any())).thenReturn(
                new FilterStage.Result(List.of(new FilterVerdict(1, true, "ok", 70).asOverflow(),
                        new FilterVerdict(2, true, "ok", 60).asUnmatched()), CALL));
    }

    @Nested
    class 결과_조립 {

        @Test
        void 슬롯_파이프라인은_route를_부르지_않는다() {
            // given
            stubHappyPath();

            // when
            pipeline.run(CHUNKS, context(twoChunks()));

            // then — 트랙 실험은 staged 탭에서만(DEV-630), 슬롯은 현행 그대로
            verifyNoInteractions(routeStage);
        }

        @Test
        void 청크마다_개념_생성_필터를_돌려_통과_문항을_전역_개념_번호와_출처로_낸다() {
            // given
            stubHappyPath();

            // when
            PipelineResult result = pipeline.run(CHUNKS, context(twoChunks()));

            // then — 유지 2문항(q1 개념 1, q3 개념 2), 출처는 문장 청크가 속한 원본 청크
            assertThat(pipeline.id()).isEqualTo("staged");
            assertThat(result.quizzes()).extracting(GeneratedQuiz::question, GeneratedQuiz::conceptIndex)
                    .containsExactly(tuple("q1", 1), tuple("q3", 2));
            assertThat(result.quizzes().get(0).provenance().chunks()).containsExactly(0);
            assertThat(result.groups()).extracting(Group::index, Group::allocated, Group::quizCount)
                    .containsExactly(tuple(1, 6, 2), tuple(2, 3, 0));
            assertThat(result.steps()).hasSize(6);
        }

        @Test
        void 개념_메타는_청크를_가로질러_전역_번호를_붙이고_구간은_청크_하나다() {
            // given
            stubHappyPath();

            // when
            Map<String, Object> meta = pipeline.run(CHUNKS, context(twoChunks())).meta();

            // then
            @SuppressWarnings("unchecked")
            List<Map<String, Object>> concepts = (List<Map<String, Object>>) meta.get("concepts");
            assertThat(concepts).extracting(c -> c.get("index"), c -> c.get("name"), c -> c.get("group"),
                            c -> c.get("quizCount"), c -> c.get("generatedCount"), c -> c.get("removedCount"))
                    .containsExactly(tuple(1, "TCP", 1, 1, 2, 1), tuple(2, "UDP", 1, 1, 1, 0),
                            tuple(3, "스레드", 2, 0, 2, 2));
            @SuppressWarnings("unchecked")
            List<Map<String, Object>> groups = (List<Map<String, Object>>) meta.get("conceptGroups");
            assertThat(groups).extracting(g -> g.get("index"), g -> g.get("fragments"), g -> g.get("concepts"))
                    .containsExactly(tuple(1, List.of(0), List.of(1, 2)), tuple(2, List.of(1), List.of(3)));
            @SuppressWarnings("unchecked")
            List<Map<String, Object>> fragments = (List<Map<String, Object>>) meta.get("fragments");
            assertThat(fragments).hasSize(2);
            assertThat(fragments.get(1).get("text")).isEqualTo("스레드 설명 하나.\n스레드 설명 둘.");
            assertThat(meta.get("fragmentUnit")).isEqualTo("sentence");
            assertThat(meta.get("learningGoal")).isEqualTo("목표1\n목표2");
            assertThat(meta).containsKeys("distances", "threshold", "finalCuts");
        }

        @Test
        void 제거_문항은_FILTER_OVERFLOW_EVIDENCE_규칙으로_removedQuizzes_에_남고_verify_요약이_맞는다() {
            // given
            stubHappyPath();

            // when
            Map<String, Object> meta = pipeline.run(CHUNKS, context(twoChunks())).meta();

            // then
            @SuppressWarnings("unchecked")
            List<Map<String, Object>> removed = (List<Map<String, Object>>) meta.get("removedQuizzes");
            assertThat(removed).extracting(r -> r.get("question"), r -> r.get("conceptIndex"), r -> r.get("score"))
                    .containsExactly(tuple("q2", 1, 10), tuple("q4", 3, 70), tuple("q5", 3, 60));
            @SuppressWarnings("unchecked")
            List<Map<String, Object>> v0 = (List<Map<String, Object>>) removed.get(0).get("violations");
            @SuppressWarnings("unchecked")
            List<Map<String, Object>> v1 = (List<Map<String, Object>>) removed.get(1).get("violations");
            @SuppressWarnings("unchecked")
            List<Map<String, Object>> v2 = (List<Map<String, Object>>) removed.get(2).get("violations");
            assertThat(v0.get(0)).containsEntry("rule", "FILTER").containsEntry("reason", "A5");
            assertThat(v1.get(0)).containsEntry("rule", "OVERFLOW");
            assertThat(v2.get(0)).containsEntry("rule", "EVIDENCE").containsEntry("reason", "ok");
            @SuppressWarnings("unchecked")
            Map<String, Object> verify = (Map<String, Object>) meta.get("verify");
            assertThat(verify).containsEntry("enabled", true).containsEntry("generated", 5).containsEntry("kept", 2)
                    .containsEntry("removedByRule", 1).containsEntry("removedByOverflow", 1)
                    .containsEntry("removedByEvidence", 1).containsEntry("judgeViolations", 1)
                    .containsEntry("ruleCounts", Map.of("FILTER", 1, "OVERFLOW", 1, "EVIDENCE", 1));
            assertThat(meta.get("quizScores")).isEqualTo(List.of(90, 80));
        }
    }

    @Nested
    class 옵션과_격리 {

        @Test
        void 슬롯_옵션의_프롬프트_모델_개수가_단계에_전달된다() {
            // given
            stubHappyPath();
            Map<String, Object> options = Map.of("percentile", 50, "minFragmentChars", 1, "minChars", 1,
                    "conceptUser", "개념 {document} {max}", "filterSystem", "SYS-F", "filterModelId", "f-model",
                    "conceptModelId", "c-model", "maxConceptsPerChunk", 5, "quizzesPerConcept", 2, "keepPerConcept", 1);

            // when
            pipeline.run(CHUNKS, context(options));

            // then — 프롬프트는 편집한 것만 바뀌고 나머지는 기본, 모델·개수는 슬롯 값
            ArgumentCaptor<StagedPrompts> prompts = ArgumentCaptor.forClass(StagedPrompts.class);
            verify(conceptStage).run(anyString(), prompts.capture(), eq("c-model"), eq(5), eq(1));
            assertThat(prompts.getValue().conceptUser()).isEqualTo("개념 {document} {max}");
            assertThat(prompts.getValue().filterSystem()).isEqualTo("SYS-F");
            assertThat(prompts.getValue().generateUser()).contains("{perConcept}");
            verify(generateStage).run(anyString(), anyList(), any(), eq("g"), eq(2), eq(1));
            verify(filterStage).run(anyString(), anyList(), anyList(), any(), eq("f-model"), eq(1), eq(1), any(), any());
            @SuppressWarnings("unchecked")
            List<String> edited = (List<String>) pipeline.run(CHUNKS, context(options)).meta().get("editedPrompts");
            assertThat(edited).containsExactly("conceptUser", "filterSystem");
        }

        @Test
        void 개념_상한을_비우면_상한_없이_실행한다() {
            // given — 슬롯 옵션에 maxConceptsPerChunk 가 없다
            stubHappyPath();

            // when
            PipelineResult result = pipeline.run(CHUNKS, context(Map.of("percentile", 50, "minFragmentChars", 1,
                    "minChars", 1)));

            // then
            verify(conceptStage).run(anyString(), any(), anyString(), isNull(), eq(1));
            assertThat(result.meta()).containsEntry("maxConceptsPerChunk", null);
        }

        @Test
        void 청크_하나의_실패는_그_청크만_비우고_chunkErrors_에_남긴다() {
            // given — 청크 2 의 개념 추출이 터진다
            stubHappyPath();
            when(conceptStage.run(anyString(), any(), anyString(), any(), eq(2)))
                    .thenThrow(new IllegalStateException("boom"));

            // when
            PipelineResult result = pipeline.run(CHUNKS, context(twoChunks()));

            // then
            assertThat(result.quizzes()).extracting(GeneratedQuiz::question).containsExactly("q1", "q3");
            @SuppressWarnings("unchecked")
            List<Map<String, Object>> errors = (List<Map<String, Object>>) result.meta().get("chunkErrors");
            assertThat(errors).hasSize(1);
            assertThat(errors.get(0)).containsEntry("chunk", 2).containsEntry("stage", "concept")
                    .containsEntry("error", "IllegalStateException: boom");
            verify(generateStage, never()).run(anyString(), anyList(), any(), anyString(), anyInt(), eq(2));
        }

        @Test
        void 개념_없는_청크는_생성_필터를_건너뛴다() {
            // given
            stubHappyPath();
            when(conceptStage.run(anyString(), any(), anyString(), any(), eq(2)))
                    .thenReturn(new ConceptStage.Result("", "", List.of(), CALL));

            // when
            PipelineResult result = pipeline.run(CHUNKS, context(twoChunks()));

            // then
            assertThat(result.groups().get(1).allocated()).isZero();
            verify(generateStage, never()).run(anyString(), anyList(), any(), anyString(), anyInt(), eq(2));
            @SuppressWarnings("unchecked")
            List<Map<String, Object>> chunks = (List<Map<String, Object>>) result.meta().get("chunkOutcomes");
            assertThat(chunks.get(1)).containsEntry("status", "SKIPPED");
        }
    }
}
