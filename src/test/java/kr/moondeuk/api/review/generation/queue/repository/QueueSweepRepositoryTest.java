package kr.moondeuk.api.review.generation.queue.repository;

import kr.moondeuk.api.review.generation.queue.repository.FairReleaseRepository;
import kr.moondeuk.api.review.generation.queue.repository.FairReleaseRepository.Stage;
import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.OptionalInt;

import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.jpa.test.autoconfigure.TestEntityManager;

import kr.moondeuk.api.review.generation.domain.QuizGenerationJob;
import kr.moondeuk.api.review.generation.queue.domain.GenerationChunking;
import kr.moondeuk.api.review.generation.queue.domain.GenerationWindow;
import kr.moondeuk.api.review.generation.queue.repository.QueueSweepRepository.Table;
import kr.moondeuk.api.review.generation.repository.QuizGenerationJobRepository;
import kr.moondeuk.api.support.AbstractPersistenceTest;

// 정체 감시 조회·선점(DEV-694) — 상태가 오래 그대로인 단위를 찾고, 재발행은 updated_at 조건부 선점으로 여러 태스크 중 한 번만 이긴다.
class QueueSweepRepositoryTest extends AbstractPersistenceTest {

    @Autowired
    FairReleaseRepository fairRelease;

    @Autowired
    QueueSweepRepository sweep;

    @Autowired
    GenerationWindowRepository windows;

    @Autowired
    GenerationChunkingRepository chunkings;

    @Autowired
    QuizGenerationJobRepository jobRepository;

    @Autowired
    TestEntityManager em;

    private static final Instant NOW = Instant.now().truncatedTo(ChronoUnit.SECONDS);

    private void backdate(String table, String idColumn, String id, Instant at) {
        em.getEntityManager().createNativeQuery("UPDATE " + table + " SET updated_at = :at WHERE " + idColumn + " = :id")
                .setParameter("at", at).setParameter("id", id).executeUpdate();
    }

    @Nested
    class 정체_조회 {

        @Test
        void 상태가_기준_시각보다_오래_그대로인_행만_오래된_순으로_찾는다() {
            // given
            windows.insertAll(List.of(GenerationWindow.pending("w-old", "j", "f", 0, 1, 5, "k0"),
                    GenerationWindow.pending("w-older", "j", "f", 1, 6, 10, "k1"),
                    GenerationWindow.pending("w-new", "j", "f", 2, 11, 15, "k2")));
            fairRelease.release(Stage.TRANSCRIBE, "j", 0);
            backdate("generation_window", "window_id", "w-old", NOW.minusSeconds(600));
            backdate("generation_window", "window_id", "w-older", NOW.minusSeconds(900));

            // when
            List<QueueSweepRepository.Stalled> stalled = sweep.stalled(Table.WINDOW, "PENDING", NOW.minusSeconds(360), 10);

            // then
            assertThat(stalled).extracting(QueueSweepRepository.Stalled::id).containsExactly("w-older", "w-old");
            assertThat(stalled).extracting(QueueSweepRepository.Stalled::jobId, QueueSweepRepository.Stalled::fileId)
                    .containsOnly(org.assertj.core.api.Assertions.tuple("j", "f"));
        }
    }

    @Nested
    class 큐_밖_창 {

        @Test
        void 큐_밖에서_차례를_기다리는_창은_오래돼도_정체가_아니다() {
            // given — w-0 만 큐에 세웠다
            windows.insertAll(List.of(GenerationWindow.pending("w-0", "j", "f", 0, 1, 5, "k0"),
                    GenerationWindow.pending("w-1", "j", "f", 1, 6, 10, "k1")));
            fairRelease.release(Stage.TRANSCRIBE, "j", 1);
            backdate("generation_window", "window_id", "w-0", NOW.minusSeconds(600));
            backdate("generation_window", "window_id", "w-1", NOW.minusSeconds(600));

            // when
            List<QueueSweepRepository.Stalled> stalled = sweep.stalled(Table.WINDOW, "PENDING", NOW.minusSeconds(360), 10);
            OptionalInt held = sweep.claim(Table.WINDOW, "w-1", "PENDING", NOW.minusSeconds(360));

            // then
            assertThat(stalled).extracting(QueueSweepRepository.Stalled::id).containsExactly("w-0");
            assertThat(held).isEmpty();
        }
    }

    @Nested
    class 선점 {

        @Test
        void 재발행은_한_번만_선점되고_횟수를_돌려준다() {
            // given
            windows.insertAll(List.of(GenerationWindow.pending("w-0", "j", "f", 0, 1, 5, "k0")));
            fairRelease.release(Stage.TRANSCRIBE, "j", 0);
            backdate("generation_window", "window_id", "w-0", NOW.minusSeconds(600));

            // when
            OptionalInt first = sweep.claim(Table.WINDOW, "w-0", "PENDING", NOW.minusSeconds(360));
            OptionalInt second = sweep.claim(Table.WINDOW, "w-0", "PENDING", NOW.minusSeconds(360));

            // then
            assertThat(first).hasValue(1);
            assertThat(second).isEmpty();
        }

        @Test
        void 오래_멈춘_파일_마무리는_ALL_CHUNKS_DONE_로_되돌린다() {
            // given
            chunkings.insert(GenerationChunking.preparing("c-1", "j", "f"));
            chunkings.startWindows("c-1", 1, GenerationChunking.Status.TRANSCRIBING);
            chunkings.advance("c-1", 0, 1, "{}", 0, 0, GenerationChunking.Status.CHUNKED);
            chunkings.markAllChunksDone("c-1");
            chunkings.claimFinalizing("c-1");
            backdate("generation_chunking", "chunking_id", "c-1", NOW.minusSeconds(1200));

            // when
            boolean reverted = sweep.revertFinalizing("c-1", NOW.minusSeconds(600));

            // then
            assertThat(reverted).isTrue();
            assertThat(chunkings.find("j", "f").orElseThrow().status()).isEqualTo(GenerationChunking.Status.ALL_CHUNKS_DONE);
        }
    }

    @Nested
    class 마무리_대기_잡 {

        @Test
        void 모든_파일이_끝났는데_RUNNING_으로_오래_남은_큐_잡을_찾는다() {
            // given
            QuizGenerationJob settled = runningQueueJob("file-1");
            QuizGenerationJob pending = runningQueueJob("file-2");
            em.getEntityManager().createNativeQuery("UPDATE quiz_generation_job_file SET status = 'SUCCEEDED' "
                    + "WHERE job_id = :jobId").setParameter("jobId", settled.getId()).executeUpdate();
            backdate("quiz_generation_job", "job_id", settled.getId(), NOW.minusSeconds(600));
            backdate("quiz_generation_job", "job_id", pending.getId(), NOW.minusSeconds(600));

            // when
            List<String> jobs = sweep.settledRunningJobs(NOW.minusSeconds(120), 10);

            // then
            assertThat(jobs).containsExactly(settled.getId());
        }

        @Test
        void 활성_잡_수는_RUNNING_인_큐_잡만_센다() {
            // given — 컨테이너 DB 에 다른 테스트 잡이 남아 있을 수 있어 증가분으로 본다
            int before = sweep.countRunningJobs();
            runningQueueJob("file-1");
            QuizGenerationJob asyncJob = QuizGenerationJob.start("member-1", "기존 경로",
                    List.of(new QuizGenerationJob.JobFile("file-9", "file-9", 1)));
            asyncJob.run();
            jobRepository.save(asyncJob);
            em.flush();

            // when
            int after = sweep.countRunningJobs();

            // then
            assertThat(after).isEqualTo(before + 1);
        }

        private QuizGenerationJob runningQueueJob(String fileId) {
            QuizGenerationJob job = QuizGenerationJob.start("member-1", "1주차",
                    List.of(new QuizGenerationJob.JobFile(fileId, fileId, 1)));
            job.useQueuePipeline();
            job.run();
            jobRepository.save(job);
            em.flush();
            return job;
        }
    }
}
