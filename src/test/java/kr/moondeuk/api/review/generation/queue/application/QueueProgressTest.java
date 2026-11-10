package kr.moondeuk.api.review.generation.queue.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import kr.moondeuk.api.review.generation.queue.domain.GenerationChunk;
import kr.moondeuk.api.review.generation.queue.domain.GenerationChunking;
import kr.moondeuk.api.review.generation.queue.repository.GenerationChunkRepository;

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

    // 메시지마다 파일 전 청크 본문을 읽지 않고 (파일, 상태, 묶음 카운터)별 개수만 읽는다(DEV-705) — 수치는 청크 목록 기반과 같아야 한다
    @Nested
    class 집계 {

        private static GenerationChunkRepository.ProgressGroup group(String fileId, GenerationChunk.Status status,
                                                                     int total, int done, int count) {
            return new GenerationChunkRepository.ProgressGroup(fileId, status, total, done, count);
        }

        @Test
        void 집계_묶음으로_계산한_청크_단계_합은_청크_목록으로_계산한_값과_같다() {
            // given — 끝 3 + 끝 3 + 개념 뒤 1/3(1 + ⅔) ×2 + 개념 뒤 0/2(1) + 대기 0
            List<GenerationChunk> chunks = List.of(chunk(GenerationChunk.Status.COMPLETED, 1, 1),
                    chunk(GenerationChunk.Status.FAILED, 0, 0), chunk(GenerationChunk.Status.CONCEPTED, 3, 1),
                    chunk(GenerationChunk.Status.CONCEPTED, 3, 1), chunk(GenerationChunk.Status.CONCEPTED, 2, 0),
                    chunk(GenerationChunk.Status.PENDING, 0, 0));
            List<GenerationChunkRepository.ProgressGroup> groups = List.of(
                    group("file", GenerationChunk.Status.COMPLETED, 1, 1, 1),
                    group("file", GenerationChunk.Status.FAILED, 0, 0, 1),
                    group("file", GenerationChunk.Status.CONCEPTED, 3, 1, 2),
                    group("file", GenerationChunk.Status.CONCEPTED, 2, 0, 1),
                    group("file", GenerationChunk.Status.PENDING, 0, 0, 1),
                    group("other", GenerationChunk.Status.COMPLETED, 0, 0, 7));
            GenerationChunking chunking = chunking(GenerationChunking.Status.CHUNKED, 1, 1, 0, 1, 6);

            // when
            Map<String, Double> steps = QueueProgress.stepsByFile(groups);

            // then
            assertThat(steps.get("file")).isCloseTo(3 + 3 + 2 * (1 + 2.0 / 3) + 1, within(1e-9));
            assertThat(steps.get("other")).isEqualTo(21.0);
            assertThat(QueueProgress.filePercent(chunking, steps.get("file")))
                    .isEqualTo(QueueProgress.filePercent(chunking, chunks));
        }

        @Test
        void 집계에_없는_파일은_청크_단계_0_으로_본다() {
            // given
            GenerationChunking chunking = chunking(GenerationChunking.Status.CHUNKED, 1, 1, 0, 1, 2);

            // when
            int percent = QueueProgress.filePercent(chunking, QueueProgress.stepsByFile(List.of()).getOrDefault("file", 0.0));

            // then
            assertThat(percent).isEqualTo(QueueProgress.filePercent(chunking, List.of()));
            assertThat(percent).isEqualTo(50);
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
