package kr.moondeuk.api.review.workbench.application.sentence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import kr.moondeuk.api.review.generation.infrastructure.ai.EmbeddingClient;
import kr.moondeuk.api.review.generation.infrastructure.ai.splitter.chunk.Chunk;
import kr.moondeuk.api.review.workbench.application.pipeline.PipelineContext;
import kr.moondeuk.api.review.workbench.application.sentence.SentenceChunking.SentenceChunk;
import kr.moondeuk.api.review.workbench.domain.FragmentSplitter.Fragment;

// 문장 청킹 — 원본 청크를 문장으로 다시 잘라 임베딩하고, 인접 거리가 백분위 임계를 넘는 경계에서 청크를 만든다.
// 파이프라인(생성)과 미리보기 API(추적)가 같은 결과를 보도록 여기 한 곳에 둔다.
class SentenceChunkerTest {

    private static final float[] X = {1f, 0f};
    private static final float[] Y = {0f, 1f};

    private static final List<Chunk> CHUNKS = List.of(
            Chunk.of("프로세스 설명 하나. 프로세스 설명 둘."), Chunk.of("스레드 설명 하나. 스레드 설명 둘."));

    private final EmbeddingClient embeddingClient = mock(EmbeddingClient.class);
    private final SentenceChunker chunker = new SentenceChunker(embeddingClient);

    private static SentenceChunkOptions options(double percentile) {
        return new SentenceChunkOptions(percentile, 1000, 1, 1, 1);
    }

    @Nested
    class 청킹 {

        @Test
        void 문장마다_임베딩해_임계를_넘는_경계에서_청크를_만들고_문장은_원본_청크를_기억한다() {
            // given — d=[0, 1, 0], 50 백분위 임계 0 → 1번 경계만 컷
            when(embeddingClient.embedAll(anyList())).thenReturn(List.of(X, X, Y, Y));

            // when
            SentenceChunking result = chunker.chunk(CHUNKS, options(50));

            // then
            verify(embeddingClient).embedAll(List.of("프로세스 설명 하나.", "프로세스 설명 둘.", "스레드 설명 하나.", "스레드 설명 둘."));
            assertThat(result.sentences()).extracting(Fragment::chunkIndex).containsExactly(0, 0, 1, 1);
            assertThat(result.distances()).containsExactly(0.0, 1.0, 0.0);
            assertThat(result.threshold()).isEqualTo(0.0);
            assertThat(result.plan().finalCuts()).containsExactly(1);
            assertThat(result.chunks()).extracting(SentenceChunk::index).containsExactly(1, 2);
            assertThat(result.chunks()).extracting(SentenceChunk::sentenceStart).containsExactly(0, 2);
            assertThat(result.chunks()).extracting(SentenceChunk::sentenceEnd).containsExactly(2, 4);
            assertThat(result.chunks()).extracting(SentenceChunk::text)
                    .containsExactly("프로세스 설명 하나.\n프로세스 설명 둘.", "스레드 설명 하나.\n스레드 설명 둘.");
            assertThat(result.chunks()).extracting(SentenceChunk::sourceChunks)
                    .containsExactly(List.of(0), List.of(1));
            assertThat(result.chunks()).extracting(SentenceChunk::chars).containsExactly(22, 20);
        }

        @Test
        void 컷이_없으면_모든_문장이_한_청크이고_출처는_걸친_원본_청크_전부다() {
            // given
            when(embeddingClient.embedAll(anyList())).thenReturn(List.of(X, X, X, X));

            // when
            SentenceChunking result = chunker.chunk(CHUNKS, options(50));

            // then
            assertThat(result.chunks()).hasSize(1);
            assertThat(result.chunks().get(0).sourceChunks()).containsExactly(0, 1);
            assertThat(result.chunks().get(0).sentenceEnd()).isEqualTo(4);
        }

        @Test
        void 창_평균_거리를_쓰면_거리_수는_그대로_문장_수_빼기_1이다() {
            // given
            when(embeddingClient.embedAll(anyList())).thenReturn(List.of(X, X, Y, Y));

            // when
            SentenceChunking result = chunker.chunk(CHUNKS, new SentenceChunkOptions(50, 1000, 1, 1, 2));

            // then
            assertThat(result.distances()).hasSize(3);
            assertThat(result.options().window()).isEqualTo(2);
        }

        @Test
        void 문장이_없으면_실패한다() {
            // when & then
            assertThatThrownBy(() -> chunker.chunk(List.of(Chunk.of("   ")), options(95)))
                    .isInstanceOf(IllegalStateException.class);
        }
    }

    @Nested
    class 옵션 {

        @Test
        void 컨텍스트_옵션이_없으면_기본값이고_창은_1_미만을_1로_올린다() {
            // when
            SentenceChunkOptions defaults = SentenceChunkOptions.from(
                    new PipelineContext(() -> List.of(), "s", "g", 30, Map.of()));
            SentenceChunkOptions windowZero = SentenceChunkOptions.from(
                    new PipelineContext(() -> List.of(), "s", "g", 30, Map.of("window", 0)));

            // then
            assertThat(defaults.percentile()).isEqualTo(SentenceChunkOptions.DEFAULT_PERCENTILE);
            assertThat(defaults.maxChars()).isEqualTo(SentenceChunkOptions.DEFAULT_MAX_CHARS);
            assertThat(defaults.minChars()).isEqualTo(SentenceChunkOptions.DEFAULT_MIN_CHARS);
            assertThat(defaults.minFragmentChars()).isEqualTo(SentenceChunkOptions.DEFAULT_MIN_FRAGMENT_CHARS);
            assertThat(defaults.window()).isEqualTo(1);
            assertThat(windowZero.window()).isEqualTo(1);
        }

        @Test
        void 요청값_기반_생성도_null은_기본값으로_채운다() {
            // when
            SentenceChunkOptions options = SentenceChunkOptions.of(50.0, null, 10, null, null);

            // then
            assertThat(options.percentile()).isEqualTo(50.0);
            assertThat(options.maxChars()).isEqualTo(SentenceChunkOptions.DEFAULT_MAX_CHARS);
            assertThat(options.minChars()).isEqualTo(10);
            assertThat(options.minFragmentChars()).isEqualTo(SentenceChunkOptions.DEFAULT_MIN_FRAGMENT_CHARS);
            assertThat(options.window()).isEqualTo(1);
        }

        @Test
        void 메타_맵은_경계_관측값과_옵션을_모두_담는다() {
            // given
            when(embeddingClient.embedAll(anyList())).thenReturn(List.of(X, X, Y, Y));

            // when
            Map<String, Object> meta = chunker.chunk(CHUNKS, options(50)).meta();

            // then
            assertThat(meta).containsKeys("distances", "threshold", "percentile", "initialCuts", "finalCuts", "median",
                    "mad", "oversizedSegments", "sentenceCount", "segmentChars", "window", "maxChars", "minChars",
                    "minFragmentChars");
            assertThat(meta.get("sentenceCount")).isEqualTo(4);
            assertThat(meta.get("segmentChars")).isEqualTo(List.of(22, 20));
        }
    }
}
