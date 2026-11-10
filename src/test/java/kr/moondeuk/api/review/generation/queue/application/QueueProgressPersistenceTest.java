package kr.moondeuk.api.review.generation.queue.application;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.jpa.test.autoconfigure.TestEntityManager;

import kr.moondeuk.api.review.generation.domain.QuizGenerationJob;
import kr.moondeuk.api.review.generation.queue.domain.GenerationChunk;
import kr.moondeuk.api.review.generation.queue.domain.GenerationChunking;
import kr.moondeuk.api.review.generation.queue.repository.GenerationChunkRepository;
import kr.moondeuk.api.review.generation.queue.repository.GenerationChunkingRepository;
import kr.moondeuk.api.review.generation.repository.QuizGenerationJobProgressRepository;
import kr.moondeuk.api.review.generation.repository.QuizGenerationJobRepository;
import kr.moondeuk.api.support.AbstractPersistenceTest;

// 큐 진행률 보고(DEV-694·DEV-705) — 실제 DB 카운터에서 잡 진행률을 계산해 올린다. 집계 쿼리로 바꿔도 수치는 그대로다:
// file-1 CHUNKED(끝 3 + 개념 뒤 1/2 → 5/6) = 91, file-2 창 4개 중 2개 끝 = 25 → 잡 ⌊95 × 116 / 200⌋ = 55.
class QueueProgressPersistenceTest extends AbstractPersistenceTest {

    @Autowired
    GenerationChunkingRepository chunkings;

    @Autowired
    GenerationChunkRepository chunks;

    @Autowired
    QuizGenerationJobProgressRepository progressRepository;

    @Autowired
    QuizGenerationJobRepository jobRepository;

    @Autowired
    TestEntityManager em;

    private QuizGenerationJob runningJob() {
        QuizGenerationJob job = QuizGenerationJob.start("member-1", "1주차", List.of(
                new QuizGenerationJob.JobFile("file-1", "a.pdf", 3), new QuizGenerationJob.JobFile("file-2", "b.pdf", 2)));
        job.useQueuePipeline();
        job.run();
        jobRepository.save(job);
        em.flush();
        em.clear();
        return job;
    }

    private int progressOf(String jobId) {
        em.flush();
        em.clear();
        return jobRepository.findById(jobId).orElseThrow().getProgress();
    }

    @Nested
    class 보고 {

        @Test
        void 파일별_DB_카운터로_잡_진행률을_올린다() {
            // given
            QuizGenerationJob job = runningJob();
            chunkings.insert(GenerationChunking.preparing("c-1", job.getId(), "file-1"));
            chunkings.startWindows("c-1", 1, GenerationChunking.Status.TRANSCRIBING);
            chunkings.advance("c-1", 0, 1, "{}", 2, 10, GenerationChunking.Status.CHUNKED);
            chunks.insertAll(List.of(GenerationChunk.pending("ch-1", job.getId(), "file-1", 1, "본문 1", "[]"),
                    GenerationChunk.pending("ch-2", job.getId(), "file-1", 2, "본문 2", "[]")));
            chunks.markConcepted("ch-1", "A", null, "FACT", null, 1);
            chunks.batchFinished("ch-1", false);
            chunks.completeIfAllBatches("ch-1");
            chunks.markConcepted("ch-2", "B", null, "FACT", null, 2);
            chunks.batchFinished("ch-2", false);
            chunkings.insert(GenerationChunking.preparing("c-2", job.getId(), "file-2"));
            chunkings.startWindows("c-2", 4, GenerationChunking.Status.TRANSCRIBING);
            chunkings.windowFinished("c-2", false);
            chunkings.windowFinished("c-2", true);
            QueueProgress progress = new QueueProgress(chunkings, chunks, progressRepository);

            // when
            progress.report(job.getId());

            // then
            assertThat(progressOf(job.getId())).isEqualTo(55);
        }

        @Test
        void 청킹_행이_없는_잡은_건드리지_않는다() {
            // given
            QuizGenerationJob job = runningJob();
            QueueProgress progress = new QueueProgress(chunkings, chunks, progressRepository);

            // when
            progress.report(job.getId());

            // then
            assertThat(progressOf(job.getId())).isZero();
        }
    }
}
