package kr.moondeuk.api.review.generation.application.cluster;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.task.SyncTaskExecutor;

import kr.moondeuk.api.review.generation.application.dto.LlmCallRecord;
import kr.moondeuk.api.review.generation.infrastructure.ai.BedrockConcurrencyLimiter;
import kr.moondeuk.api.review.generation.infrastructure.ai.LlmClient;
import kr.moondeuk.api.review.generation.infrastructure.ai.splitter.chunk.Chunk;
import kr.moondeuk.api.review.quiz.domain.QuizCommand;
import kr.moondeuk.api.review.quiz.exception.NoValidQuizException;
import kr.moondeuk.api.support.ClusterPrompts;

class ClusterQuizGeneratorTest {

    private static final float[] X = {1f, 0f};
    private static final float[] Y = {0f, 1f};
    private static final List<Chunk> CHUNKS = List.of(Chunk.of("가0"), Chunk.of("나1"), Chunk.of("가2"), Chunk.of("나3"));
    private static final LlmCallRecord EXTRACT_CALL = new LlmCallRecord("extract", null, null, 10, 5, 1L);

    private LlmClient llmClient;
    private ConceptExtractor extractor;

    @BeforeEach
    void setUp() {
        llmClient = mock(LlmClient.class);
        extractor = mock(ConceptExtractor.class);
    }

    private ClusterQuizGenerator generator(int maxInputTokens) {
        return new ClusterQuizGenerator(llmClient, extractor, ClusterPrompts.realProvider(), new SyncTaskExecutor(),
                new BedrockConcurrencyLimiter(8), maxInputTokens);
    }

    private static QuizCommand quiz(String question) {
        return new QuizCommand(question, "정답", List.of("정답", "오답1", "오답2", "오답3"));
    }

    @Test
    void 프로덕션_옵션은_개념_수_k로_클러스터마다_1문항을_만들고_전체를_클러스터_순으로_돌려준다() {
        when(extractor.extract(eq(CHUNKS), eq(null)))
                .thenReturn(new ConceptExtractor.Extraction("학습 목표", List.of("A: a", "B: b"), EXTRACT_CALL));
        when(llmClient.generateQuizCommandsFromMarkdown(anyString(), anyString()))
                .thenAnswer(inv -> List.of(quiz("Q:" + inv.getArgument(0))));

        ClusterGeneration result = generator(100_000).generate(CHUNKS, () -> List.of(X, Y, X, Y),
                ClusterOptions.production(20, "concepts", "summary-model"));

        assertThat(result.k()).isEqualTo(2);
        assertThat(result.kSource()).isEqualTo("concepts");
        assertThat(result.clusters()).extracting(ClusterGeneration.ClusterQuizzes::members)
                .containsExactly(List.of(0, 2), List.of(1, 3));
        assertThat(result.allQuizzes()).extracting(QuizCommand::question)
                .containsExactly("Q:가0\n\n가2", "Q:나1\n\n나3");
        assertThat(result.learningGoal()).isEqualTo("학습 목표");
    }

    @Test
    void 클러스터_원문_합이_토큰_마진을_넘으면_k_하한을_올려_한_호출이_마진_안에_들게_한다() {
        // 청크 4개 × 약 4000자 → 추정 토큰이 마진(2000)의 3배 이상 → 개념 1개여도 k ≥ ceil(총/마진)
        String big = "가".repeat(4000);
        List<Chunk> chunks = List.of(Chunk.of(big), Chunk.of(big), Chunk.of(big), Chunk.of(big));
        when(extractor.extract(eq(chunks), eq(null)))
                .thenReturn(new ConceptExtractor.Extraction("목표", List.of("A: a"), EXTRACT_CALL));
        when(llmClient.generateQuizCommandsFromMarkdown(anyString(), anyString()))
                .thenAnswer(inv -> List.of(quiz("Q")));

        ClusterGeneration result = generator(2_000).generate(chunks, () -> List.of(X, Y, X, Y),
                ClusterOptions.production(20, "concepts", "summary-model"));

        assertThat(result.k()).isGreaterThan(1);
        assertThat(result.kSource()).isEqualTo("tokens");
        assertThat(result.k()).isLessThanOrEqualTo(3); // cap = min(20, 청크 수−1)
    }

    @Test
    void 한_클러스터가_유효_문항_없음이면_그_클러스터만_빈_결과이고_나머지는_생성된다() {
        // given — 실 클라이언트는 유효 문항 0개일 때 NoValidQuizException 을 던진다(sanitize).
        // 클러스터 하나가 비어도 파일 전체가 실패하면 안 된다 (DEV-422)
        when(extractor.extract(eq(CHUNKS), eq(null)))
                .thenReturn(new ConceptExtractor.Extraction("학습 목표", List.of("A: a", "B: b"), EXTRACT_CALL));
        when(llmClient.generateQuizCommandsFromMarkdown(anyString(), anyString())).thenAnswer(inv -> {
            if (((String) inv.getArgument(0)).startsWith("가0")) {
                throw new NoValidQuizException();
            }
            return List.of(quiz("Q:" + inv.getArgument(0)));
        });

        // when
        ClusterGeneration result = generator(100_000).generate(CHUNKS, () -> List.of(X, Y, X, Y),
                ClusterOptions.production(20, "concepts", "summary-model"));

        // then — 빈 클러스터는 항목으로 남고(관측), 나머지 클러스터 문항은 그대로 나온다
        assertThat(result.emptyClusterIndexes()).containsExactly(1);
        assertThat(result.allQuizzes()).extracting(QuizCommand::question).containsExactly("Q:나1\n\n나3");
    }

    @Test
    void chooseK는_개념_예산_청크_순으로_최솟값과_출처를_고른다() {
        assertThat(ClusterQuizGenerator.chooseK(5, 20, 10).value()).isEqualTo(5);
        assertThat(ClusterQuizGenerator.chooseK(5, 3, 10).source()).isEqualTo("budget");
        assertThat(ClusterQuizGenerator.chooseK(5, 20, 3).source()).isEqualTo("chunks");
        assertThat(ClusterQuizGenerator.chooseK(0, 20, 1).value()).isEqualTo(1);
    }
}
