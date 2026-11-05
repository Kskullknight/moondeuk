package kr.moondeuk.api.review.generation.queue.application;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import kr.moondeuk.api.review.generation.queue.domain.GenerationChunk;
import kr.moondeuk.api.review.generation.queue.domain.GenerationChunking;

// 큐 경로 진행률(DEV-694) — 기존 단계 진행률(StagedProgress)과 같은 구간을 DB 카운터로 계산한다:
// 준비 0 · 창 전사 5→45 · 청킹 끝 50 · 청크 단계(개념 1 + 생성·필터 2, 묶음 비율) 50→100 · 끝난 파일 100. 잡은 파일 평균의 95% 까지.
class QueueProgressTest {

    private static GenerationChunking chunking(GenerationChunking.Status status, Integer windows, int done, int failed,
                                               int next, int chunksTotal) {
        return new GenerationChunking("c", "job", "file", status, windows, done, failed, next, 0, chunksTotal, 0, null, 0,
                null, null, null);
    }

    private static GenerationChunk chunk(GenerationChunk.Status status, int batchesTotal, int batchesDone) {
        return new GenerationChunk("ch", "job", "file", 1, status, "t", "[]", null, null, null, null, null, batchesTotal,
                batchesDone, 0, null, null);
    }

    @Nested
    class 파일 {

        @Test
        void 준비_중은_0_창_전사는_끝난_창_비율로_5에서_45() {
            assertThat(QueueProgress.filePercent(chunking(GenerationChunking.Status.PREPARING, null, 0, 0, 0, 0), List.of()))
                    .isZero();
            assertThat(QueueProgress.filePercent(chunking(GenerationChunking.Status.TRANSCRIBING, 4, 1, 1, 0, 0), List.of()))
                    .isEqualTo(25);
        }

        @Test
        void 청킹이_끝나면_50부터_청크_단계_비율로_100까지() {
            // given — 청크 2개: 하나는 끝(3), 하나는 개념 뒤 묶음 2개 중 1개 끝(1 + 2·½ = 2) → 5/6
            List<GenerationChunk> chunks = List.of(chunk(GenerationChunk.Status.COMPLETED, 1, 1),
                    chunk(GenerationChunk.Status.CONCEPTED, 2, 1));

            // when
            int percent = QueueProgress.filePercent(chunking(GenerationChunking.Status.CHUNKED, 1, 1, 0, 1, 2), chunks);

            // then
            assertThat(percent).isEqualTo(91);
        }

        @Test
        void 끝난_파일은_100() {
            assertThat(QueueProgress.filePercent(chunking(GenerationChunking.Status.FAILED, 2, 0, 2, 2, 0), List.of()))
                    .isEqualTo(100);
            assertThat(QueueProgress.filePercent(chunking(GenerationChunking.Status.ALL_CHUNKS_DONE, 2, 2, 0, 2, 3),
                    List.of())).isEqualTo(100);
        }
    }

    @Nested
    class 잡 {

        @Test
        void 잡은_파일_평균의_95퍼센트까지만_오른다() {
            assertThat(QueueProgress.jobPercent(List.of(100, 100))).isEqualTo(95);
            assertThat(QueueProgress.jobPercent(List.of(100, 0))).isEqualTo(47);
            assertThat(QueueProgress.jobPercent(List.of())).isZero();
        }
    }
}
