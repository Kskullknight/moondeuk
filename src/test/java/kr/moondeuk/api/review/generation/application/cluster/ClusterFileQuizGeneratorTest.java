package kr.moondeuk.api.review.generation.application.cluster;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import kr.moondeuk.api.content.domain.Content;
import kr.moondeuk.api.content.domain.FileType;
import kr.moondeuk.api.review.generation.application.cluster.ClusterGeneration.ClusterQuizzes;
import kr.moondeuk.api.review.generation.application.dto.LlmCallRecord;
import kr.moondeuk.api.review.generation.exception.EmptyQuizSourceException;
import kr.moondeuk.api.review.generation.infrastructure.ai.EmbeddingClient;
import kr.moondeuk.api.review.generation.infrastructure.ai.LlmClient;
import kr.moondeuk.api.review.generation.infrastructure.ai.splitter.FileSplitter;
import kr.moondeuk.api.review.generation.infrastructure.ai.splitter.FileSplitterFactory;
import kr.moondeuk.api.review.generation.infrastructure.ai.splitter.chunk.Chunk;
import kr.moondeuk.api.review.quiz.domain.QuizCommand;
import kr.moondeuk.api.review.quiz.exception.NoValidQuizException;

class ClusterFileQuizGeneratorTest {

    private static final Content MD = Content.create("c1", "m", "노트.md", FileType.MD, 1L, "https://s3/n.md");
    private static final LlmCallRecord CALL = new LlmCallRecord("generate", 1, null, 1, 1, 1L);

    private FileSplitterFactory splitterFactory;
    private FileSplitter splitter;
    private EmbeddingClient embeddingClient;
    private LlmClient llmClient;
    private ClusterQuizGenerator clusterGenerator;

    @BeforeEach
    void setUp() {
        splitterFactory = mock(FileSplitterFactory.class);
        splitter = mock(FileSplitter.class);
        embeddingClient = mock(EmbeddingClient.class);
        llmClient = mock(LlmClient.class);
        clusterGenerator = mock(ClusterQuizGenerator.class);
        when(splitterFactory.create(eq(FileType.MD), eq(500), isNull(), isNull())).thenReturn(splitter);
        when(embeddingClient.embedAll(any())).thenReturn(List.of(new float[]{1f, 0f}, new float[]{0f, 1f}));
    }

    // 청크 2개짜리 기존 테스트가 클러스터 경로를 그대로 타도록 minChunks 는 2 로 둔다 — 폴백은 전용 테스트에서 검증
    private ClusterFileQuizGenerator generator(int budget) {
        return generator(budget, 2);
    }

    private ClusterFileQuizGenerator generator(int budget, int minChunks) {
        return generator(budget, minChunks, "gen-model");
    }

    private ClusterFileQuizGenerator generator(int budget, int minChunks, String generationModelId) {
        return new ClusterFileQuizGenerator(splitterFactory, embeddingClient, llmClient, clusterGenerator,
                budget, 500, minChunks, generationModelId, "summary-model");
    }

    private static QuizCommand quiz(String q) {
        return new QuizCommand(q, "정답", List.of("정답", "오답1", "오답2", "오답3"));
    }

    @SafeVarargs
    private static ClusterGeneration generationOf(List<QuizCommand>... perCluster) {
        List<ClusterQuizzes> clusters = new java.util.ArrayList<>();
        for (int i = 0; i < perCluster.length; i++) {
            clusters.add(new ClusterQuizzes(i + 1, List.of(i), perCluster[i], CALL, perCluster[i].size()));
        }
        return new ClusterGeneration(clusters, "목표", "extract", List.of("A"), "concepts", clusters.size(), "concepts",
                2, new double[0], Map.of(), List.of(), 1, true);
    }

    @Test
    void 청킹_임베딩_클러스터_생성_결과를_클러스터_순으로_합쳐_돌려준다() {
        List<Chunk> chunks = List.of(Chunk.of("a"), Chunk.of("b"));
        when(splitter.splitFile(MD)).thenReturn(chunks);
        ArgumentCaptor<ClusterOptions> options = ArgumentCaptor.forClass(ClusterOptions.class);
        when(clusterGenerator.generate(eq(chunks), any(), options.capture()))
                .thenReturn(generationOf(List.of(quiz("q1")), List.of(quiz("q2"))));

        List<QuizCommand> result = generator(20).generate(MD);

        assertThat(result).extracting(QuizCommand::question).containsExactly("q1", "q2");
        assertThat(options.getValue().kMethod()).isEqualTo("concepts");
        assertThat(options.getValue().totalBudget()).isEqualTo(20);
        assertThat(options.getValue().summaryModelId()).isEqualTo("summary-model");
    }

    @Test
    void 예산을_넘는_문항은_절단한다() {
        List<Chunk> chunks = List.of(Chunk.of("a"), Chunk.of("b"));
        when(splitter.splitFile(MD)).thenReturn(chunks);
        when(clusterGenerator.generate(eq(chunks), any(), any()))
                .thenReturn(generationOf(List.of(quiz("q1"), quiz("q2")), List.of(quiz("q3"))));

        assertThat(generator(2).generate(MD)).extracting(QuizCommand::question).containsExactly("q1", "q2");
    }

    @Test
    void 청크가_없으면_빈_소스_예외_전부_빈_클러스터면_유효_문항_없음_예외다() {
        when(splitter.splitFile(MD)).thenReturn(List.of());
        assertThatThrownBy(() -> generator(20).generate(MD)).isInstanceOf(EmptyQuizSourceException.class);

        List<Chunk> chunks = List.of(Chunk.of("a"), Chunk.of("b"));
        when(splitter.splitFile(MD)).thenReturn(chunks);
        when(clusterGenerator.generate(eq(chunks), any(), any())).thenReturn(generationOf(List.of(), List.of()));
        assertThatThrownBy(() -> generator(20).generate(MD)).isInstanceOf(NoValidQuizException.class);
    }

    @Test
    @SuppressWarnings("unchecked")
    void 임베딩_supplier는_호출_전까지_계산하지_않고_한_번_계산되면_재사용한다() {
        List<Chunk> chunks = List.of(Chunk.of("a"), Chunk.of("b"));
        when(splitter.splitFile(MD)).thenReturn(chunks);
        ArgumentCaptor<Supplier<List<float[]>>> embeddingsCaptor = ArgumentCaptor.forClass(Supplier.class);
        when(clusterGenerator.generate(eq(chunks), embeddingsCaptor.capture(), any()))
                .thenReturn(generationOf(List.of(quiz("q1"))));

        generator(20).generate(MD);

        // clusterGenerator 모킹은 supplier를 호출하지 않으므로, generate() 리턴 시점까지 임베딩은 계산되지 않아야 한다
        verify(embeddingClient, never()).embedAll(any());

        Supplier<List<float[]>> embeddings = embeddingsCaptor.getValue();
        List<float[]> first = embeddings.get();
        List<float[]> second = embeddings.get();

        verify(embeddingClient, times(1)).embedAll(any());
        assertThat(second).isSameAs(first);
    }

    @Test
    void generateFromChunks는_분할을_건너뛰고_전달받은_청크로_바로_클러스터_생성한다() {
        // given — 텍스트 변환 경로(PdfTranscribeQuizGenerator)처럼 청킹이 이미 끝난 청크를 직접 넘기는 경우
        List<Chunk> chunks = List.of(Chunk.of("a"), Chunk.of("b"));
        when(clusterGenerator.generate(eq(chunks), any(), any()))
                .thenReturn(generationOf(List.of(quiz("q1")), List.of(quiz("q2"))));

        List<QuizCommand> result = generator(20).generateFromChunks(MD, chunks);

        assertThat(result).extracting(QuizCommand::question).containsExactly("q1", "q2");
        verify(splitterFactory, never()).create(any(), org.mockito.ArgumentMatchers.anyInt(), any(), any());
    }

    @Test
    void 청크가_minChunks보다_적으면_클러스터_생성기를_거치지_않고_통째_마크다운_생성_결과를_돌려준다() {
        // given — 청크 2개(minChunks 3 미만). 클러스터링하면 k≤1 → 1문항으로 끝나므로 v4 프롬프트로 통째 생성한다
        List<Chunk> chunks = List.of(Chunk.of("a"), Chunk.of("b"));
        when(splitter.splitFile(MD)).thenReturn(chunks);
        when(llmClient.generateQuizCommandsFromMarkdown("gen-model", "a\n\nb", null))
                .thenReturn(List.of(quiz("w1"), quiz("w2"), quiz("w3")));

        // when
        List<QuizCommand> result = generator(20, 3).generate(MD);

        // then — 임베딩·클러스터 생성은 아예 호출되지 않는다
        assertThat(result).extracting(QuizCommand::question).containsExactly("w1", "w2", "w3");
        verify(clusterGenerator, never()).generate(any(), any(), any());
        verify(embeddingClient, never()).embedAll(any());
    }

    @Test
    void 생성_모델_설정이_production_옵션의_생성_개념_모델로_전달된다() {
        // 운영 생성 모델 설정(CLUSTER_GENERATION_MODEL_ID)이 "openai:" 면 RoutingLlmClient 가 OpenAI 로 보낸다 (DEV-590)
        List<Chunk> chunks = List.of(Chunk.of("a"), Chunk.of("b"));
        when(splitter.splitFile(MD)).thenReturn(chunks);
        ArgumentCaptor<ClusterOptions> options = ArgumentCaptor.forClass(ClusterOptions.class);
        when(clusterGenerator.generate(eq(chunks), any(), options.capture()))
                .thenReturn(generationOf(List.of(quiz("q1"))));

        generator(20, 2, "openai:gpt-6-luna").generate(MD);

        assertThat(options.getValue().generationModelId()).isEqualTo("openai:gpt-6-luna");
        assertThat(options.getValue().conceptModelId()).isEqualTo("openai:gpt-6-luna");
        assertThat(options.getValue().summaryModelId()).isEqualTo("summary-model");
    }

    @Test
    void 생성_모델_설정이_비어_있으면_production_옵션은_null로_Bedrock_기본_모델이다() {
        List<Chunk> chunks = List.of(Chunk.of("a"), Chunk.of("b"));
        when(splitter.splitFile(MD)).thenReturn(chunks);
        ArgumentCaptor<ClusterOptions> options = ArgumentCaptor.forClass(ClusterOptions.class);
        when(clusterGenerator.generate(eq(chunks), any(), options.capture()))
                .thenReturn(generationOf(List.of(quiz("q1"))));

        generator(20, 2, " ").generate(MD);

        assertThat(options.getValue().generationModelId()).isNull();
        assertThat(options.getValue().conceptModelId()).isNull();
    }

    @Test
    void 청크가_부족한_짧은_문서_폴백도_생성_모델_설정을_쓴다() {
        List<Chunk> chunks = List.of(Chunk.of("a"), Chunk.of("b"));
        when(splitter.splitFile(MD)).thenReturn(chunks);
        when(llmClient.generateQuizCommandsFromMarkdown("openai:gpt-6-luna", "a\n\nb", null))
                .thenReturn(List.of(quiz("w1")));

        List<QuizCommand> result = generator(20, 3, "openai:gpt-6-luna").generate(MD);

        assertThat(result).extracting(QuizCommand::question).containsExactly("w1");
        verify(llmClient, never()).generateQuizCommandsFromMarkdown(any());
    }

    @Test
    void 생성_모델_설정이_없는_짧은_문서_폴백은_모델_미지정_오버로드로_Bedrock_기본_모델이다() {
        List<Chunk> chunks = List.of(Chunk.of("a"), Chunk.of("b"));
        when(splitter.splitFile(MD)).thenReturn(chunks);
        when(llmClient.generateQuizCommandsFromMarkdown("a\n\nb")).thenReturn(List.of(quiz("w1")));

        List<QuizCommand> result = generator(20, 3, null).generate(MD);

        assertThat(result).extracting(QuizCommand::question).containsExactly("w1");
        verify(llmClient, never()).generateQuizCommandsFromMarkdown(any(), any(), any());
    }
}
