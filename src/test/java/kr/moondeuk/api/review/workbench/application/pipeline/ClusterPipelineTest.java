package kr.moondeuk.api.review.workbench.application.pipeline;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.core.task.SyncTaskExecutor;

import kr.moondeuk.api.review.generation.application.dto.LlmCallRecord;
import kr.moondeuk.api.review.generation.exception.EmptyQuizSourceException;
import kr.moondeuk.api.review.generation.infrastructure.ai.BedrockConcurrencyLimiter;
import kr.moondeuk.api.review.generation.infrastructure.ai.LlmClient;
import kr.moondeuk.api.review.generation.infrastructure.ai.splitter.chunk.Chunk;
import kr.moondeuk.api.review.quiz.domain.QuizCommand;
import kr.moondeuk.api.review.generation.application.cluster.ConceptExtractor;
import kr.moondeuk.api.review.generation.application.cluster.ClusterQuizGenerator;
import kr.moondeuk.api.review.workbench.domain.PipelineResult;
import kr.moondeuk.api.review.workbench.domain.Provenance;
import kr.moondeuk.api.support.ClusterPrompts;

class ClusterPipelineTest {

    private static final float[] X = {1f, 0f};
    private static final float[] Y = {0f, 1f};
    // 청크 4개, 임베딩 X Y X Y → k=2면 {0,2},{1,3}
    private static final List<Chunk> CHUNKS = List.of(Chunk.of("가0"), Chunk.of("나1"), Chunk.of("가2"),
            Chunk.of("나3"));
    private static final LlmCallRecord EXTRACT_CALL = new LlmCallRecord("extract", null, "gen-model", 10, 5, 1L);

    private LlmClient llmClient;
    private ConceptExtractor extractor;

    @BeforeEach
    void setUp() {
        llmClient = mock(LlmClient.class);
        extractor = mock(ConceptExtractor.class);
    }

    private static QuizCommand quiz(String question) {
        return new QuizCommand(question, "정답", List.of("정답", "오답1", "오답2", "오답3"));
    }

    private ClusterPipeline pipeline() {
        return new ClusterPipeline(new ClusterQuizGenerator(llmClient, extractor, ClusterPrompts.realProvider(),
                new SyncTaskExecutor(), new BedrockConcurrencyLimiter(8), 100_000));
    }

    private PipelineContext context(int budget, String model) {
        return context(budget, model, Map.of());
    }

    private PipelineContext context(int budget, String model, Map<String, Object> options) {
        return new PipelineContext(() -> List.of(X, Y, X, Y), "summary-model", model, budget, options);
    }

    @Test
    void 개념_수로_k를_정해_클러스터마다_원문을_이어붙여_1문항씩_생성하고_흩어진_출처를_남긴다() {
        // given — 개념 2개 → k=2
        when(extractor.extract(eq(CHUNKS), eq("gen-model")))
                .thenReturn(new ConceptExtractor.Extraction("학습 목표 요약", List.of("A: a", "B: b"), EXTRACT_CALL));
        when(llmClient.generateQuizCommandsFromMarkdown(eq("gen-model"), anyString(), anyString()))
                .thenAnswer(inv -> List.of(quiz("Q:" + inv.getArgument(1))));

        // when
        PipelineResult result = pipeline().run(CHUNKS, context(25, "gen-model"));

        // then — 클러스터 {0,2},{1,3}: 원문은 인덱스 순으로 연결
        ArgumentCaptor<String> markdown = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<String> instruction = ArgumentCaptor.forClass(String.class);
        verify(llmClient, times(2))
                .generateQuizCommandsFromMarkdown(eq("gen-model"), markdown.capture(), instruction.capture());
        assertThat(markdown.getAllValues()).containsExactly("가0\n\n가2", "나1\n\n나3");
        assertThat(instruction.getAllValues().get(0)).contains("학습 목표 요약").contains("1개만");
        assertThat(result.quizzes()).extracting(PipelineResult.GeneratedQuiz::provenance)
                .containsExactly(Provenance.scattered(List.of(0, 2)), Provenance.scattered(List.of(1, 3)));
        assertThat(result.groups()).hasSize(2);
        assertThat(result.groups().get(0).chunks()).containsExactly(0, 2);
        assertThat(result.groups().get(0).chunkStart()).isEqualTo(0);
        assertThat(result.groups().get(0).chunkEnd()).isEqualTo(3);
        assertThat(result.groups().get(0).allocated()).isEqualTo(1);
        assertThat(result.meta()).containsEntry("quizzesPerCluster", 1).containsEntry("injectLearningGoal", true)
                .containsEntry("kMethod", "concepts").containsEntry("dendrogramK", 2)
                .containsEntry("learningGoalSource", "extract");
        assertThat((double[]) result.meta().get("mergeDistances")).hasSize(3);
        assertThat(result.groups().get(0).quizCount()).isEqualTo(1);
        assertThat(result.steps()).extracting(LlmCallRecord::kind).containsExactly("extract", "generate", "generate");
        assertThat(result.steps().get(1).segment()).isEqualTo(1);
        assertThat(result.meta()).containsEntry("learningGoal", "학습 목표 요약")
                .containsEntry("conceptCount", 2).containsEntry("k", 2).containsEntry("kSource", "concepts");
        assertThat(result.meta().get("clusters")).isEqualTo(List.of(List.of(0, 2), List.of(1, 3)));
        assertThat(result.meta().get("emptyClusters")).isEqualTo(List.of());
    }

    @Test
    void 생성_모델이_없으면_프로덕션_기본_경로를_쓴다() {
        when(extractor.extract(eq(CHUNKS), any()))
                .thenReturn(new ConceptExtractor.Extraction("목표", List.of("A: a"), EXTRACT_CALL));
        when(llmClient.generateQuizCommandsFromMarkdown(anyString(), anyString())).thenReturn(List.of(quiz("q")));

        // when — 개념 1개 → k=1, 클러스터 하나
        PipelineResult result = pipeline().run(CHUNKS, context(25, null));

        // then
        verify(llmClient).generateQuizCommandsFromMarkdown(eq("가0\n\n나1\n\n가2\n\n나3"), anyString());
        verify(llmClient, never()).generateQuizCommandsFromMarkdown(anyString(), anyString(), anyString());
        assertThat(result.quizzes()).hasSize(1);
        assertThat(result.groups().get(0).chunks()).containsExactly(0, 1, 2, 3);
    }

    @Test
    void 초과_생성은_1개로_절단하고_빈_생성은_빈_그룹으로_기록한다() {
        when(extractor.extract(eq(CHUNKS), eq("gen-model")))
                .thenReturn(new ConceptExtractor.Extraction("목표", List.of("A: a", "B: b"), EXTRACT_CALL));
        when(llmClient.generateQuizCommandsFromMarkdown(eq("gen-model"), eq("가0\n\n가2"), anyString()))
                .thenReturn(List.of(quiz("q1"), quiz("q2")));
        when(llmClient.generateQuizCommandsFromMarkdown(eq("gen-model"), eq("나1\n\n나3"), anyString()))
                .thenReturn(List.of());

        // when
        PipelineResult result = pipeline().run(CHUNKS, context(25, "gen-model"));

        // then
        assertThat(result.quizzes()).extracting(PipelineResult.GeneratedQuiz::question).containsExactly("q1");
        assertThat(result.groups()).extracting(PipelineResult.Group::quizCount).containsExactly(1, 0);
        assertThat(result.meta().get("emptyClusters")).isEqualTo(List.of(2));
    }

    @Test
    void 개념이_없으면_실패한다() {
        when(extractor.extract(eq(CHUNKS), any()))
                .thenReturn(new ConceptExtractor.Extraction("", List.of(), EXTRACT_CALL));

        // DEV-568 — 판독 불가 자료는 EMPTY_CONTENT로 분류돼야 하므로 EmptyQuizSourceException을 던진다
        assertThatThrownBy(() -> pipeline().run(CHUNKS, context(25, "gen-model")))
                .isInstanceOf(EmptyQuizSourceException.class);
        verify(llmClient, never()).generateQuizCommandsFromMarkdown(anyString(), anyString(), anyString());
    }

    @Test
    void 옵션으로_클러스터당_문항_학습목표_미주입을_바꾼다() {
        // given — 개념 2개 → k=2, 클러스터당 2문항, 학습 목표 미주입
        when(extractor.extract(eq(CHUNKS), eq("gen-model")))
                .thenReturn(new ConceptExtractor.Extraction("목표", List.of("A: a", "B: b"), EXTRACT_CALL));
        when(llmClient.generateQuizCommandsFromMarkdown(eq("gen-model"), anyString(), anyString()))
                .thenAnswer(inv -> List.of(quiz("q1"), quiz("q2"), quiz("q3")));
        Map<String, Object> options = Map.of("quizzesPerCluster", 2, "injectLearningGoal", false);

        // when
        PipelineResult result = pipeline().run(CHUNKS, context(25, "gen-model", options));

        // then — 입력은 여전히 클러스터 전체, 문항은 클러스터당 2개로 절단, 지시문에 학습 목표 없음
        ArgumentCaptor<String> markdown = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<String> instruction = ArgumentCaptor.forClass(String.class);
        verify(llmClient, times(2))
                .generateQuizCommandsFromMarkdown(eq("gen-model"), markdown.capture(), instruction.capture());
        assertThat(markdown.getAllValues()).containsExactly("가0\n\n가2", "나1\n\n나3");
        assertThat(instruction.getAllValues().get(0)).contains("2개만").doesNotContain("목표");
        assertThat(result.quizzes()).hasSize(4);
        assertThat(result.groups()).extracting(PipelineResult.Group::allocated).containsExactly(2, 2);
        assertThat(result.meta()).containsEntry("k", 2).containsEntry("kSource", "concepts")
                .containsEntry("injectLearningGoal", false);
    }

    private static final LlmCallRecord SUMMARY_CALL = new LlmCallRecord("summary", 1, "summary-model", 10, 5, 1L);

    @Test
    void 덴드로그램_방식은_개념_추출_없이_그룹_요약으로_학습_목표를_만들고_급증점으로_k를_정한다() {
        // X Y X Y의 급증점은 k=2. 개념 추출은 호출되지 않는다
        when(extractor.learningGoalFromSummaries(eq(CHUNKS), eq("summary-model")))
                .thenReturn(new ConceptExtractor.LearningGoal("요약 목표", List.of(SUMMARY_CALL)));
        when(llmClient.generateQuizCommandsFromMarkdown(eq("gen-model"), anyString(), anyString()))
                .thenReturn(List.of(quiz("q")));

        PipelineResult result = pipeline().run(CHUNKS, context(25, "gen-model", Map.of("kMethod", "dendrogram")));

        verify(extractor, never()).extract(any(), any());
        ArgumentCaptor<String> instruction = ArgumentCaptor.forClass(String.class);
        verify(llmClient, times(2)).generateQuizCommandsFromMarkdown(eq("gen-model"), anyString(), instruction.capture());
        assertThat(instruction.getValue()).contains("요약 목표");
        assertThat(result.steps()).extracting(LlmCallRecord::kind).containsExactly("summary", "generate", "generate");
        assertThat(result.meta()).containsEntry("kMethod", "dendrogram").containsEntry("k", 2)
                .containsEntry("kSource", "dendrogram").containsEntry("learningGoalSource", "summaries")
                .containsEntry("learningGoal", "요약 목표");
        assertThat(result.meta()).doesNotContainKey("concepts");
        assertThat(result.groups()).extracting(PipelineResult.Group::chunks)
                .containsExactly(List.of(0, 2), List.of(1, 3));
    }

    @Test
    void leiden_방식은_kNN_커뮤니티가_곧_클러스터이고_상한을_넘으면_합친다() {
        when(extractor.learningGoalFromSummaries(eq(CHUNKS), eq("summary-model")))
                .thenReturn(new ConceptExtractor.LearningGoal("목표", List.of(SUMMARY_CALL)));
        when(llmClient.generateQuizCommandsFromMarkdown(eq("gen-model"), anyString(), anyString()))
                .thenReturn(List.of(quiz("q")));

        // 이웃 1개: 0↔2, 1↔3만 연결 → 커뮤니티 2개. 개념 수(1)와 무관
        PipelineResult two = pipeline().run(CHUNKS, context(25, "gen-model",
                Map.of("kMethod", "leiden", "leidenNeighbors", 1)));
        assertThat(two.meta()).containsEntry("kMethod", "leiden").containsEntry("k", 2)
                .containsEntry("kSource", "leiden").containsEntry("communities", 2).containsEntry("mergedToCap", false)
                .containsEntry("leidenNeighbors", 1).containsEntry("leidenResolution", 1.0);
        assertThat(two.groups()).extracting(PipelineResult.Group::chunks).containsExactly(List.of(0, 2), List.of(1, 3));

        // 예산 1 → 상한 1 → 커뮤니티 2개를 하나로 합침
        PipelineResult capped = pipeline().run(CHUNKS, context(1, "gen-model",
                Map.of("kMethod", "leiden", "leidenNeighbors", 1)));
        assertThat(capped.meta()).containsEntry("k", 1).containsEntry("kSource", "budget")
                .containsEntry("communities", 2).containsEntry("mergedToCap", true);
        assertThat(capped.groups().get(0).chunks()).containsExactly(0, 1, 2, 3);
    }

    @Test
    void 알_수_없는_k_방식은_실패한다() {
        when(extractor.extract(eq(CHUNKS), any()))
                .thenReturn(new ConceptExtractor.Extraction("목표", List.of("A: a"), EXTRACT_CALL));

        assertThatThrownBy(() -> pipeline().run(CHUNKS, context(25, "gen-model", Map.of("kMethod", "silhouette"))))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void 클러스터당_문항이_2면_예산_절반이_k_상한이다() {
        when(extractor.extract(eq(CHUNKS), eq("gen-model")))
                .thenReturn(new ConceptExtractor.Extraction("목표", List.of("A: a", "B: b", "C: c"), EXTRACT_CALL));
        when(llmClient.generateQuizCommandsFromMarkdown(eq("gen-model"), anyString(), anyString()))
                .thenReturn(List.of(quiz("q")));

        // 예산 3, 클러스터당 2 → floor(3/2)=1 → k=1
        PipelineResult result = pipeline().run(CHUNKS, context(3, "gen-model", Map.of("quizzesPerCluster", 2)));

        assertThat(result.meta()).containsEntry("k", 1).containsEntry("kSource", "budget");
    }

    @Test
    void k는_개념수_예산_청크수감1_중_최소이고_최소_1이다() {
        assertThat(ClusterQuizGenerator.chooseK(30, 25, 70)).isEqualTo(new ClusterQuizGenerator.KChoice(25, "budget"));
        assertThat(ClusterQuizGenerator.chooseK(10, 25, 70))
                .isEqualTo(new ClusterQuizGenerator.KChoice(10, "concepts"));
        assertThat(ClusterQuizGenerator.chooseK(10, 25, 4)).isEqualTo(new ClusterQuizGenerator.KChoice(3, "chunks"));
        assertThat(ClusterQuizGenerator.chooseK(10, 25, 1)).isEqualTo(new ClusterQuizGenerator.KChoice(1, "chunks"));
        // 동률은 concepts > budget > chunks 순으로 출처를 밝힌다
        assertThat(ClusterQuizGenerator.chooseK(5, 5, 6)).isEqualTo(new ClusterQuizGenerator.KChoice(5, "concepts"));
    }

    @Test
    void 슬롯_옵션의_개념_모델은_개념_추출에만_쓰이고_생성은_생성_모델이다() {
        // given
        when(extractor.extract(eq(CHUNKS), eq("concept-model")))
                .thenReturn(new ConceptExtractor.Extraction("학습 목표 요약", List.of("A: a", "B: b"), EXTRACT_CALL));
        when(llmClient.generateQuizCommandsFromMarkdown(eq("gen-model"), anyString(), anyString()))
                .thenAnswer(inv -> List.of(quiz("Q:" + inv.getArgument(1))));

        // when
        PipelineResult result = pipeline().run(CHUNKS, context(25, "gen-model",
                Map.of("conceptModelId", "concept-model")));

        // then
        assertThat(result.quizzes()).hasSize(2);
        verify(extractor).extract(eq(CHUNKS), eq("concept-model"));
        verify(extractor, never()).extract(eq(CHUNKS), eq("gen-model"));
        verify(llmClient, times(2)).generateQuizCommandsFromMarkdown(eq("gen-model"), anyString(), anyString());
    }
}
