package kr.moondeuk.api.review.generation.application.cluster;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.task.SyncTaskExecutor;

import kr.moondeuk.api.review.generation.application.cluster.ClusterGeneration.ClusterQuizzes;
import kr.moondeuk.api.review.generation.application.cluster.ClusterGeneration.ClusterQuizzes.EmptyReason;
import kr.moondeuk.api.review.generation.application.dto.LlmCallRecord;
import kr.moondeuk.api.review.generation.exception.ConceptExtractionEmptyException;
import kr.moondeuk.api.review.generation.exception.EmptyQuizSourceException;
import kr.moondeuk.api.review.generation.exception.NotQuizzableSourceException;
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
    void 개념_추출이_비면_ConceptExtractionEmpty예외로_실패한다() {
        // DEV-568·DEV-598 — 판독 불가 자료는 CONCEPT_EXTRACTION_EMPTY(재시도 무의미)로 분류돼야 한다. IllegalState(UNKNOWN)가
        // 아니라 ConceptExtractionEmptyException을 던져 파일 실패 정책이 사유 코드를 제대로 매기게 한다.
        when(extractor.extract(eq(CHUNKS), eq("gen-model")))
                .thenReturn(new ConceptExtractor.Extraction("핵심 개념이 없습니다", List.of(), EXTRACT_CALL));

        assertThatThrownBy(() ->
                        generator(100_000).generate(CHUNKS, () -> List.of(X, Y, X, Y),
                                ClusterOptions.production(20, "concepts", "gen-model", "summary-model")))
                .isInstanceOf(ConceptExtractionEmptyException.class);
    }

    @Test
    void 한_클러스터의_출제_거절은_빈_클러스터로_남기고_나머지는_살린다() {
        // given — 부분 실패 정책(DEV-422) 유지: 클러스터 하나가 거절돼도 파일 전체를 실패시키지 않는다.
        when(extractor.extract(eq(CHUNKS), eq("gen-model")))
                .thenReturn(new ConceptExtractor.Extraction("학습 목표", List.of("A: a", "B: b"), EXTRACT_CALL));
        when(llmClient.generateQuizCommandsFromMarkdown(eq("gen-model"), anyString(), anyString()))
                .thenAnswer(inv -> {
                    String markdown = inv.getArgument(1);
                    if (markdown.startsWith("가")) {
                        throw new NotQuizzableSourceException();
                    }
                    return List.of(quiz("Q:" + markdown));
                });

        // when
        ClusterGeneration result = generator(100_000).generate(CHUNKS, () -> List.of(X, Y, X, Y),
                ClusterOptions.production(20, "concepts", "gen-model", "summary-model"));

        // then — 거절 클러스터는 REFUSED, 문항이 나온 클러스터는 NONE 으로 남는다 (DEV-598)
        assertThat(result.allQuizzes()).extracting(QuizCommand::question).containsExactly("Q:나1\n\n나3");
        assertThat(result.emptyClusterIndexes()).hasSize(1);
        assertThat(result.clusters()).extracting(ClusterQuizzes::emptyReason)
                .containsExactly(EmptyReason.REFUSED, EmptyReason.NONE);
        assertThat(result.allRefused()).isFalse();
    }

    @Test
    void 모든_클러스터가_출제_거절이면_allRefused가_참이다() {
        // given
        when(extractor.extract(eq(CHUNKS), eq("gen-model")))
                .thenReturn(new ConceptExtractor.Extraction("학습 목표", List.of("A: a", "B: b"), EXTRACT_CALL));
        when(llmClient.generateQuizCommandsFromMarkdown(eq("gen-model"), anyString(), anyString()))
                .thenThrow(new NotQuizzableSourceException());

        // when
        ClusterGeneration result = generator(100_000).generate(CHUNKS, () -> List.of(X, Y, X, Y),
                ClusterOptions.production(20, "concepts", "gen-model", "summary-model"));

        // then
        assertThat(result.clusters()).extracting(ClusterQuizzes::emptyReason)
                .containsExactly(EmptyReason.REFUSED, EmptyReason.REFUSED);
        assertThat(result.allRefused()).isTrue();
    }

    @Test
    void 클러스터_마크다운이_비어_EmptyQuizSource면_구조_불량과_같이_INVALID로_남긴다() {
        // given — 빈 입력은 거절이 아니므로 전부 비어도 NOT_QUIZZABLE_SOURCE 로 올리지 않는다 (DEV-598)
        when(extractor.extract(eq(CHUNKS), eq("gen-model")))
                .thenReturn(new ConceptExtractor.Extraction("학습 목표", List.of("A: a", "B: b"), EXTRACT_CALL));
        when(llmClient.generateQuizCommandsFromMarkdown(eq("gen-model"), anyString(), anyString()))
                .thenThrow(new EmptyQuizSourceException());

        // when
        ClusterGeneration result = generator(100_000).generate(CHUNKS, () -> List.of(X, Y, X, Y),
                ClusterOptions.production(20, "concepts", "gen-model", "summary-model"));

        // then
        assertThat(result.clusters()).extracting(ClusterQuizzes::emptyReason)
                .containsExactly(EmptyReason.INVALID, EmptyReason.INVALID);
        assertThat(result.allRefused()).isFalse();
    }

    @Test
    void 프로덕션_옵션은_개념_수_k로_클러스터마다_1문항을_만들고_전체를_클러스터_순으로_돌려준다() {
        when(extractor.extract(eq(CHUNKS), eq("gen-model")))
                .thenReturn(new ConceptExtractor.Extraction("학습 목표", List.of("A: a", "B: b"), EXTRACT_CALL));
        when(llmClient.generateQuizCommandsFromMarkdown(eq("gen-model"), anyString(), anyString()))
                .thenAnswer(inv -> List.of(quiz("Q:" + inv.getArgument(1))));

        ClusterGeneration result = generator(100_000).generate(CHUNKS, () -> List.of(X, Y, X, Y),
                ClusterOptions.production(20, "concepts", "gen-model", "summary-model"));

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
        when(extractor.extract(eq(chunks), eq("gen-model")))
                .thenReturn(new ConceptExtractor.Extraction("목표", List.of("A: a"), EXTRACT_CALL));
        when(llmClient.generateQuizCommandsFromMarkdown(eq("gen-model"), anyString(), anyString()))
                .thenAnswer(inv -> List.of(quiz("Q")));

        ClusterGeneration result = generator(2_000).generate(chunks, () -> List.of(X, Y, X, Y),
                ClusterOptions.production(20, "concepts", "gen-model", "summary-model"));

        assertThat(result.k()).isGreaterThan(1);
        assertThat(result.kSource()).isEqualTo("tokens");
        assertThat(result.k()).isLessThanOrEqualTo(3); // cap = min(20, 청크 수−1)
    }

    @Test
    void 한_클러스터가_유효_문항_없음이면_그_클러스터만_빈_결과이고_나머지는_생성된다() {
        // given — 실 클라이언트는 유효 문항 0개일 때 NoValidQuizException 을 던진다(sanitize).
        // 클러스터 하나가 비어도 파일 전체가 실패하면 안 된다 (DEV-422)
        when(extractor.extract(eq(CHUNKS), eq("gen-model")))
                .thenReturn(new ConceptExtractor.Extraction("학습 목표", List.of("A: a", "B: b"), EXTRACT_CALL));
        when(llmClient.generateQuizCommandsFromMarkdown(eq("gen-model"), anyString(), anyString())).thenAnswer(inv -> {
            if (((String) inv.getArgument(1)).startsWith("가0")) {
                throw new NoValidQuizException();
            }
            return List.of(quiz("Q:" + inv.getArgument(1)));
        });

        // when
        ClusterGeneration result = generator(100_000).generate(CHUNKS, () -> List.of(X, Y, X, Y),
                ClusterOptions.production(20, "concepts", "gen-model", "summary-model"));

        // then — 빈 클러스터는 항목으로 남고(관측), 나머지 클러스터 문항은 그대로 나온다
        assertThat(result.emptyClusterIndexes()).containsExactly(1);
        assertThat(result.allQuizzes()).extracting(QuizCommand::question).containsExactly("Q:나1\n\n나3");
        assertThat(result.clusters()).extracting(ClusterQuizzes::emptyReason)
                .containsExactly(EmptyReason.INVALID, EmptyReason.NONE);
    }

    @Test
    void 청크가_적어도_문항_수는_개념_수와_예산으로_정하고_클러스터_분량에_비례해_나눈다() {
        // given — 개념 10개·예산 20인데 청크는 4개뿐 → k=3. 문항 수는 청크 수와 무관하게 min(10, 20)=10
        when(extractor.extract(eq(CHUNKS), eq("gen-model"))).thenReturn(new ConceptExtractor.Extraction("학습 목표",
                java.util.stream.IntStream.range(0, 10).mapToObj(i -> "개념" + i).toList(), EXTRACT_CALL));
        when(llmClient.generateQuizCommandsFromMarkdown(eq("gen-model"), anyString(), anyString()))
                .thenAnswer(inv -> java.util.stream.IntStream.range(0, 20).mapToObj(i -> quiz("Q" + i)).toList());

        // when
        ClusterGeneration result = generator(100_000).generate(CHUNKS, () -> List.of(X, Y, X, Y),
                ClusterOptions.production(20, "concepts", "gen-model", "summary-model"));

        // then — 청크 2개짜리 클러스터가 가장 많이 받고, 합은 목표 문항 수(초과 생성은 배분 수로 절단)
        assertThat(result.k()).isEqualTo(3);
        assertThat(result.clusters()).extracting(ClusterGeneration.ClusterQuizzes::planned).containsExactly(4, 3, 3);
        assertThat(result.allQuizzes()).hasSize(10);
    }

    @Test
    void 클러스터별_생성_지시는_배분된_문항_수를_요구한다() {
        // given
        when(extractor.extract(eq(CHUNKS), eq("gen-model"))).thenReturn(new ConceptExtractor.Extraction("학습 목표",
                java.util.stream.IntStream.range(0, 10).mapToObj(i -> "개념" + i).toList(), EXTRACT_CALL));
        java.util.List<String> instructions = java.util.Collections.synchronizedList(new java.util.ArrayList<>());
        when(llmClient.generateQuizCommandsFromMarkdown(eq("gen-model"), anyString(), anyString())).thenAnswer(inv -> {
            instructions.add(inv.getArgument(2));
            return List.of(quiz("Q"));
        });

        // when
        generator(100_000).generate(CHUNKS, () -> List.of(X, Y, X, Y),
                ClusterOptions.production(20, "concepts", "gen-model", "summary-model"));

        // then
        assertThat(instructions).anyMatch(text -> text.contains("정확히 4개"));
        assertThat(instructions).filteredOn(text -> text.contains("정확히 3개")).hasSize(2);
    }

    @Test
    void allocate는_최소_보장_후_나머지를_가중치_비례로_나누고_끝수는_큰_나머지부터_준다() {
        assertThat(ClusterQuizGenerator.allocate(20, 1, List.of(8000, 8000, 6000))).containsExactly(7, 7, 6);
        assertThat(ClusterQuizGenerator.allocate(10, 1, List.of(4, 2, 2))).containsExactly(4, 3, 3);
        // 목표가 최소 보장 합보다 작으면 최소 보장만 — 클러스터를 비우지 않는다
        assertThat(ClusterQuizGenerator.allocate(2, 1, List.of(5, 5, 5))).containsExactly(1, 1, 1);
        // 가중치가 전부 0이어도 균등하게
        assertThat(ClusterQuizGenerator.allocate(5, 1, List.of(0, 0))).containsExactly(3, 2);
    }

    @Test
    void chooseK는_개념_예산_청크_순으로_최솟값과_출처를_고른다() {
        assertThat(ClusterQuizGenerator.chooseK(5, 20, 10).value()).isEqualTo(5);
        assertThat(ClusterQuizGenerator.chooseK(5, 3, 10).source()).isEqualTo("budget");
        assertThat(ClusterQuizGenerator.chooseK(5, 20, 3).source()).isEqualTo("chunks");
        assertThat(ClusterQuizGenerator.chooseK(0, 20, 1).value()).isEqualTo(1);
    }
}
