package kr.moondeuk.api.review.generation.queue.application;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import kr.moondeuk.api.review.generation.queue.domain.GenerationChunk;
import kr.moondeuk.api.review.generation.queue.domain.GenerationChunking;
import kr.moondeuk.api.review.generation.queue.repository.GenerationChunkRepository;
import kr.moondeuk.api.review.generation.queue.repository.GenerationChunkingRepository;
import kr.moondeuk.api.support.AbstractPersistenceTest;

// 2단 카운터(DEV-694) — 묶음 종결이 청크 카운터를, 마지막 묶음이 청크 종결을, 청크 종결이 파일 카운터를 올린다.
// 청킹이 끝났고(CHUNKED) 모든 청크가 끝난 순간을 한 번만 참으로 돌려준다 — 그 호출자가 파일 마무리를 맡는다.
class ChunkCompletionTest extends AbstractPersistenceTest {

    @Autowired
    GenerationChunkingRepository chunkings;

    @Autowired
    GenerationChunkRepository chunks;

    ChunkCompletion completion;

    @BeforeEach
    void setUp() {
        completion = new ChunkCompletion(chunkings, chunks);
        chunkings.insert(GenerationChunking.preparing("c-1", "job-1", "file-1"));
        chunkings.startWindows("c-1", 1, GenerationChunking.Status.TRANSCRIBING);
        chunks.insertAll(List.of(GenerationChunk.pending("ch-1", "job-1", "file-1", 1, "본문", "[]"),
                GenerationChunk.pending("ch-2", "job-1", "file-1", 2, "본문", "[]")));
        chunks.markConcepted("ch-1", "주제", null, "FACT", null, 2);
    }

    private void chunked() {
        chunkings.advance("c-1", 0, 1, "{}", 2, 10, GenerationChunking.Status.CHUNKED);
    }

    @Nested
    class 묶음_종결 {

        @Test
        void 마지막_묶음이_아니면_청크도_파일도_끝나지_않는다() {
            // given
            chunked();

            // when
            boolean allDone = completion.batchFinished("ch-1", "job-1", "file-1", false);

            // then
            assertThat(allDone).isFalse();
            assertThat(chunks.findById("ch-1").orElseThrow().status()).isEqualTo(GenerationChunk.Status.CONCEPTED);
            assertThat(chunkings.find("job-1", "file-1").orElseThrow().chunksDone()).isZero();
        }

        @Test
        void 마지막_묶음이면_청크를_끝내고_파일_완료_수를_올린다() {
            // given
            chunked();
            completion.batchFinished("ch-1", "job-1", "file-1", false);

            // when
            boolean allDone = completion.batchFinished("ch-1", "job-1", "file-1", true);

            // then
            assertThat(allDone).isFalse();
            assertThat(chunks.findById("ch-1").orElseThrow().status()).isEqualTo(GenerationChunk.Status.COMPLETED);
            assertThat(chunkings.find("job-1", "file-1").orElseThrow().chunksDone()).isEqualTo(1);
        }
    }

    @Nested
    class 파일의_모든_청크 {

        @Test
        void 청킹이_끝났고_마지막_청크가_끝나면_한_번만_참이다() {
            // given
            chunked();
            completion.batchFinished("ch-1", "job-1", "file-1", false);
            completion.batchFinished("ch-1", "job-1", "file-1", false);

            // when
            boolean allDone = completion.chunkFinished("job-1", "file-1");

            // then
            assertThat(allDone).isTrue();
            assertThat(chunkings.find("job-1", "file-1").orElseThrow().status())
                    .isEqualTo(GenerationChunking.Status.ALL_CHUNKS_DONE);
        }

        @Test
        void 청킹_중이면_청크가_다_끝나도_파일은_끝나지_않는다() {
            // given — 청킹이 아직 창을 더 받는 중(CHUNKING)
            chunkings.advance("c-1", 0, 1, "{}", 2, 10, GenerationChunking.Status.CHUNKING);
            completion.chunkFinished("job-1", "file-1");

            // when
            boolean allDone = completion.chunkFinished("job-1", "file-1");

            // then
            assertThat(allDone).isFalse();
        }
    }
}
