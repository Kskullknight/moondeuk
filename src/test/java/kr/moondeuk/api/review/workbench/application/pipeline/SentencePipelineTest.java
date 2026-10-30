package kr.moondeuk.api.review.workbench.application.pipeline;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import kr.moondeuk.api.review.generation.application.SegmentQuizGenerator;
import kr.moondeuk.api.review.generation.application.dto.LlmCallRecord;
import kr.moondeuk.api.review.generation.application.dto.SegmentGeneration;
import kr.moondeuk.api.review.generation.application.dto.SegmentGeneration.SegmentQuizzes;
import kr.moondeuk.api.review.generation.application.dto.SegmentSpec;
import kr.moondeuk.api.review.generation.infrastructure.ai.EmbeddingClient;
import kr.moondeuk.api.review.generation.infrastructure.ai.splitter.chunk.Chunk;
import kr.moondeuk.api.review.quiz.domain.QuizCommand;
import kr.moondeuk.api.review.generation.application.sentence.SentenceChunkOptions;
import kr.moondeuk.api.review.generation.application.sentence.SentenceChunker;
import kr.moondeuk.api.review.workbench.domain.PipelineResult;
import kr.moondeuk.api.review.workbench.domain.PipelineResult.GeneratedQuiz;
import kr.moondeuk.api.review.workbench.domain.PipelineResult.Group;

// 문장 파이프라인 — 전사 전체를 문장으로 나눠 임베딩하고, 인접 문장 거리가 백분위 임계를 넘는 곳에서 청크를 만든 뒤
// 청크마다 원문으로 직접 생성한다(글자 수 비례 배분, 요약·중요도 LLM 없음). 출처는 문장이 속한 원본 청크로 투영한다.
class SentencePipelineTest {

    private static final float[] X = {1f, 0f};
    private static final float[] Y = {0f, 1f};

    // 원본 청크 2개 × 문장 2개: 앞 둘(X) 과 뒤 둘(Y) 사이에서 의미가 바뀐다
    private static final List<Chunk> CHUNKS = List.of(
            Chunk.of("프로세스 설명 하나. 프로세스 설명 둘."), Chunk.of("스레드 설명 하나. 스레드 설명 둘."));

    private final EmbeddingClient embeddingClient = mock(EmbeddingClient.class);
    private final SegmentQuizGenerator generator = mock(SegmentQuizGenerator.class);
    private final SentencePipeline pipeline = new SentencePipeline(new SentenceChunker(embeddingClient), generator);

    private static QuizCommand quiz(String question) {
        return new QuizCommand(question, "정답", List.of("정답", "오답1", "오답2", "오답3"));
    }

    private static SegmentGeneration generation(SegmentQuizzes... segments) {
        return new SegmentGeneration(List.of(segments),
                List.of(new LlmCallRecord("generate", 1, "g", 10, 5, 1L)));
    }

    private static PipelineContext context(Map<String, Object> options) {
        return new PipelineContext(() -> {
            throw new AssertionError("공유 임베딩(원본 청크 기준)은 쓰지 않는다");
        }, "s", "g", 30, options);
    }

    @Nested
    class 청킹과_생성 {

        @Test
        void 문장을_임베딩해_임계를_넘는_경계에서_청크를_만들고_청크마다_비례_생성에_넘긴다() {
            // given — d=[0, 1, 0], 50 백분위 임계 0 → 1번 경계만 컷 → 청크 [문장0,1], [문장2,3]
            when(embeddingClient.embedAll(anyList())).thenReturn(List.of(X, X, Y, Y));
            when(generator.generateProportional(anyList(), anyList(), anyInt(), anyString())).thenReturn(generation(
                    new SegmentQuizzes(1, 0, 1, 0, null, 2, List.of(quiz("q1"), quiz("q2"))),
                    new SegmentQuizzes(2, 1, 2, 0, null, 1, List.of(quiz("q3")))));

            // when
            PipelineResult result = pipeline.run(CHUNKS, context(Map.of("minFragmentChars", 1, "percentile", 50,
                    "maxChars", 1000, "minChars", 1)));

            // then — 문장 4개를 그대로 임베딩했고, 청크 텍스트는 문장을 줄바꿈으로 이은 것
            verify(embeddingClient).embedAll(List.of("프로세스 설명 하나.", "프로세스 설명 둘.", "스레드 설명 하나.", "스레드 설명 둘."));
            @SuppressWarnings("unchecked")
            ArgumentCaptor<List<Chunk>> chunks = ArgumentCaptor.forClass(List.class);
            @SuppressWarnings("unchecked")
            ArgumentCaptor<List<SegmentSpec>> specs = ArgumentCaptor.forClass(List.class);
            verify(generator).generateProportional(chunks.capture(), specs.capture(), eq(30), eq("g"));
            assertThat(chunks.getValue()).extracting(Chunk::getText)
                    .containsExactly("프로세스 설명 하나.\n프로세스 설명 둘.", "스레드 설명 하나.\n스레드 설명 둘.");
            assertThat(specs.getValue()).extracting(SegmentSpec::chunkStart).containsExactly(0, 1);
            assertThat(specs.getValue()).extracting(SegmentSpec::chunkEnd).containsExactly(1, 2);

            // 출처·그룹은 문장이 속한 원본 청크로 투영
            assertThat(result.quizzes()).extracting(GeneratedQuiz::question).containsExactly("q1", "q2", "q3");
            assertThat(result.quizzes()).extracting(q -> q.provenance().chunks())
                    .containsExactly(List.of(0), List.of(0), List.of(1));
            assertThat(result.groups()).extracting(Group::index).containsExactly(1, 2);
            assertThat(result.groups()).extracting(Group::chunks).containsExactly(List.of(0), List.of(1));
            assertThat(result.groups()).extracting(Group::allocated).containsExactly(2, 1);
            assertThat(result.groups()).extracting(Group::quizCount).containsExactly(2, 1);
            assertThat(result.steps()).extracting(LlmCallRecord::kind).containsExactly("generate");
        }

        @Test
        void 한_청크가_원본_청크_여럿에_걸치면_출처는_그_청크들_전부다() {
            // given — 거리 전부 0 → 컷 없음 → 문장 4개가 한 청크
            when(embeddingClient.embedAll(anyList())).thenReturn(List.of(X, X, X, X));
            when(generator.generateProportional(anyList(), anyList(), anyInt(), anyString())).thenReturn(generation(
                    new SegmentQuizzes(1, 0, 1, 0, null, 3, List.of(quiz("q1")))));

            // when
            PipelineResult result = pipeline.run(CHUNKS, context(Map.of("minFragmentChars", 1, "maxChars", 1000,
                    "minChars", 1)));

            // then
            assertThat(result.groups()).hasSize(1);
            assertThat(result.groups().get(0).chunks()).containsExactly(0, 1);
            assertThat(result.groups().get(0).chunkStart()).isEqualTo(0);
            assertThat(result.groups().get(0).chunkEnd()).isEqualTo(2);
            assertThat(result.quizzes().get(0).provenance().chunks()).containsExactly(0, 1);
        }

        @Test
        void 조각이_없으면_실패한다() {
            // when & then
            assertThatThrownBy(() -> pipeline.run(List.of(Chunk.of("   ")), context(Map.of())))
                    .isInstanceOf(IllegalStateException.class);
        }
    }

    @Nested
    class 옵션과_메타 {

        @Test
        void 경계_관측값과_옵션을_메타에_남긴다() {
            // given
            when(embeddingClient.embedAll(anyList())).thenReturn(List.of(X, X, Y, Y));
            when(generator.generateProportional(anyList(), anyList(), anyInt(), anyString())).thenReturn(generation(
                    new SegmentQuizzes(1, 0, 1, 0, null, 1, List.of(quiz("q1"))),
                    new SegmentQuizzes(2, 1, 2, 0, null, 1, List.of(quiz("q2")))));

            // when
            PipelineResult result = pipeline.run(CHUNKS, context(Map.of("minFragmentChars", 1, "percentile", 50,
                    "maxChars", 1000, "minChars", 1)));

            // then
            Map<String, Object> meta = result.meta();
            assertThat(((double[]) meta.get("distances"))[1]).isEqualTo(1.0);
            assertThat(meta.get("threshold")).isEqualTo(0.0);
            assertThat(meta.get("percentile")).isEqualTo(50.0);
            assertThat(meta.get("initialCuts")).isEqualTo(List.of(1));
            assertThat(meta.get("finalCuts")).isEqualTo(List.of(1));
            assertThat(meta.get("sentenceCount")).isEqualTo(4);
            assertThat(meta.get("segmentChars")).isEqualTo(List.of(22, 20));
            assertThat(meta.get("window")).isEqualTo(1);
            assertThat(meta.get("maxChars")).isEqualTo(1000);
            assertThat(meta.get("minChars")).isEqualTo(1);
            assertThat(meta.get("minFragmentChars")).isEqualTo(1);
            assertThat(meta).containsKeys("median", "mad", "oversizedSegments");
        }

        @Test
        void 옵션이_없으면_백분위_95와_크기_기본값을_쓴다() {
            // given — 기본 minFragmentChars(20) 미만 문장은 이웃에 붙어 청크마다 문장 하나가 된다
            when(embeddingClient.embedAll(anyList())).thenReturn(List.of(X, Y));
            when(generator.generateProportional(anyList(), anyList(), anyInt(), anyString())).thenReturn(generation(
                    new SegmentQuizzes(1, 0, 1, 0, null, 1, List.of(quiz("q1")))));

            // when
            PipelineResult result = pipeline.run(CHUNKS, context(Map.of()));

            // then
            Map<String, Object> meta = result.meta();
            assertThat(meta.get("percentile")).isEqualTo(SentenceChunkOptions.DEFAULT_PERCENTILE);
            assertThat(meta.get("maxChars")).isEqualTo(SentenceChunkOptions.DEFAULT_MAX_CHARS);
            assertThat(meta.get("minChars")).isEqualTo(SentenceChunkOptions.DEFAULT_MIN_CHARS);
            assertThat(meta.get("minFragmentChars")).isEqualTo(SentenceChunkOptions.DEFAULT_MIN_FRAGMENT_CHARS);
            assertThat(meta.get("sentenceCount")).isEqualTo(2);
        }

        @Test
        void 창_옵션은_1_미만을_1로_올린다() {
            // given
            when(embeddingClient.embedAll(anyList())).thenReturn(List.of(X, X, Y, Y));
            when(generator.generateProportional(anyList(), anyList(), anyInt(), anyString())).thenReturn(generation(
                    new SegmentQuizzes(1, 0, 1, 0, null, 1, List.of(quiz("q1")))));

            // when
            PipelineResult result = pipeline.run(CHUNKS, context(Map.of("minFragmentChars", 1, "window", 0,
                    "maxChars", 1000, "minChars", 1)));

            // then
            assertThat(result.meta().get("window")).isEqualTo(1);
        }
    }

    @Test
    void 파이프라인_id_는_sentence() {
        // when & then
        assertThat(pipeline.id()).isEqualTo("sentence");
    }
}
