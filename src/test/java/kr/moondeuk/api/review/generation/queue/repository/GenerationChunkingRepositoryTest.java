package kr.moondeuk.api.review.generation.queue.repository;

import java.time.Instant;
import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import kr.moondeuk.api.review.generation.queue.domain.GenerationChunking;
import kr.moondeuk.api.review.generation.queue.domain.GenerationChunking.Status;
import kr.moondeuk.api.support.AbstractPersistenceTest;

// 파일 하나의 청킹 커서·자투리·카운터(DEV-694) — 청킹 워커는 잠근 행의 next_window 부터 이어서 처리하고,
// 청크가 끝날 때마다 chunks_done 을 올려 "청킹이 끝났고(CHUNKED) 모든 청크가 끝났다"를 한 트랜잭션만 보게 한다.
class GenerationChunkingRepositoryTest extends AbstractPersistenceTest {

    @Autowired
    GenerationChunkingRepository repository;

    private GenerationChunking preparing() {
        GenerationChunking chunking = GenerationChunking.preparing("c-1", "job-1", "file-1");
        repository.insert(chunking);
        return chunking;
    }

    @Nested
    class 준비 {

        @Test
        void 준비_중으로_만든_행을_잡과_파일로_찾고_잠가서_읽는다() {
            // given
            preparing();

            // when
            GenerationChunking found = repository.find("job-1", "file-1").orElseThrow();
            GenerationChunking locked = repository.lock("job-1", "file-1").orElseThrow();

            // then
            assertThat(found.status()).isEqualTo(Status.PREPARING);
            assertThat(found.windowsTotal()).isNull();
            assertThat(found.nextWindow()).isZero();
            assertThat(found.stateJson()).isNull();
            assertThat(locked.id()).isEqualTo("c-1");
            assertThat(repository.findAllByJob("job-1")).extracting(GenerationChunking::fileId).containsExactly("file-1");
        }

        @Test
        void 창_수를_정하며_준비_중에서_한_번만_다음_상태로_넘어간다() {
            // given
            preparing();

            // when
            boolean first = repository.startWindows("c-1", 7, Status.TRANSCRIBING);
            boolean again = repository.startWindows("c-1", 9, Status.TRANSCRIBING);

            // then
            assertThat(first).isTrue();
            assertThat(again).isFalse();
            GenerationChunking found = repository.find("job-1", "file-1").orElseThrow();
            assertThat(found.status()).isEqualTo(Status.TRANSCRIBING);
            assertThat(found.windowsTotal()).isEqualTo(7);
        }
    }

    // DEV-702: 창을 자르는 대로 넣는 동안 PREPARING·창 수 NULL 을 유지하고, 다 자르면 창 수를 확정한다
    @Nested
    class 자르는_중 {

        @Test
        void 창을_넣을_때마다_준비_중일_때만_갱신을_알린다() {
            preparing();

            boolean during = repository.windowSliced("c-1");
            repository.markFailed("c-1", "UNKNOWN", "실패");
            boolean afterFailed = repository.windowSliced("c-1");

            assertThat(during).isTrue();
            assertThat(afterFailed).isFalse();
        }

        @Test
        void 다_자르면_창_수를_확정하고_아직_소비_전이면_전사_중으로_넘어간다() {
            preparing();

            boolean first = repository.finishSlicing("c-1", 3);
            boolean again = repository.finishSlicing("c-1", 4);

            assertThat(first).isTrue();
            assertThat(again).isFalse();
            assertThat(repository.find("job-1", "file-1").orElseThrow())
                    .extracting(GenerationChunking::status, GenerationChunking::windowsTotal)
                    .containsExactly(Status.TRANSCRIBING, 3);
        }

        @Test
        void 자르는_동안_청킹이_이미_창을_소비했으면_청킹_중으로_넘어간다() {
            preparing();
            repository.advance("c-1", 0, 2, "{}", 1, 10, Status.PREPARING);

            repository.finishSlicing("c-1", 5);

            assertThat(repository.find("job-1", "file-1").orElseThrow())
                    .extracting(GenerationChunking::status, GenerationChunking::windowsTotal,
                            GenerationChunking::nextWindow)
                    .containsExactly(Status.CHUNKING, 5, 2);
        }
    }

    @Nested
    class 청킹_진행 {

        @Test
        void 창이_끝날_때마다_완료_실패_수를_올린다() {
            // given
            preparing();
            repository.startWindows("c-1", 3, Status.TRANSCRIBING);

            // when
            repository.windowFinished("c-1", false);
            repository.windowFinished("c-1", false);
            repository.windowFinished("c-1", true);

            // then
            GenerationChunking found = repository.find("job-1", "file-1").orElseThrow();
            assertThat(found.windowsDone()).isEqualTo(2);
            assertThat(found.windowsFailed()).isEqualTo(1);
        }

        @Test
        void 커서는_기대한_창_번호일_때만_전진하고_상태_청크_문장_수를_함께_갱신한다() {
            // given
            preparing();
            repository.startWindows("c-1", 3, Status.TRANSCRIBING);

            // when
            boolean advanced = repository.advance("c-1", 0, 2, "{\"s\":1}", 3, 40, Status.CHUNKING);
            boolean stale = repository.advance("c-1", 0, 1, "{\"s\":0}", 1, 10, Status.CHUNKING);

            // then
            assertThat(advanced).isTrue();
            assertThat(stale).isFalse();
            GenerationChunking found = repository.find("job-1", "file-1").orElseThrow();
            assertThat(found.nextWindow()).isEqualTo(2);
            assertThat(found.stateJson()).isEqualTo("{\"s\":1}");
            assertThat(found.chunksTotal()).isEqualTo(3);
            assertThat(found.sentencesTotal()).isEqualTo(40);
            assertThat(found.status()).isEqualTo(Status.CHUNKING);
        }

        @Test
        void 청킹_실패_횟수를_세어_돌려준다() {
            // given
            preparing();

            // when
            int first = repository.recordChunkingFailure("c-1");
            int second = repository.recordChunkingFailure("c-1");

            // then
            assertThat(first).isEqualTo(1);
            assertThat(second).isEqualTo(2);
        }

        // DEV-705: 실패 수는 "연속" 실패다 — 커서가 전진(성공)하면 0 으로 돌아가, 긴 문서에 흩어진 일시 오류가 쌓여 파일을 실패시키지 않는다
        @Test
        void 커서가_전진하면_청킹_실패_횟수가_0_으로_돌아간다() {
            // given
            preparing();
            repository.startWindows("c-1", 3, Status.TRANSCRIBING);
            repository.recordChunkingFailure("c-1");
            repository.recordChunkingFailure("c-1");

            // when
            repository.advance("c-1", 0, 1, "{}", 1, 10, Status.CHUNKING);

            // then
            assertThat(repository.find("job-1", "file-1").orElseThrow().chunkingAttempts()).isZero();
            assertThat(repository.recordChunkingFailure("c-1")).isEqualTo(1);
        }

        @Test
        void 전진하지_못한_갱신은_실패_횟수를_건드리지_않는다() {
            // given
            preparing();
            repository.startWindows("c-1", 3, Status.TRANSCRIBING);
            repository.recordChunkingFailure("c-1");

            // when — 기대한 커서가 아니라 0행
            boolean stale = repository.advance("c-1", 1, 2, "{}", 1, 10, Status.CHUNKING);

            // then
            assertThat(stale).isFalse();
            assertThat(repository.find("job-1", "file-1").orElseThrow().chunkingAttempts()).isEqualTo(1);
        }
    }

    @Nested
    class 청킹_임대 {

        private static final Instant NOW = Instant.parse("2026-11-03T05:00:00Z");

        @Test
        void 임대는_비어_있거나_만료됐을_때만_한_워커가_얻는다() {
            // given
            GenerationChunking chunking = preparing();

            // when
            boolean first = repository.tryLease(chunking.id(), NOW, NOW.plusSeconds(300));
            boolean whileHeld = repository.tryLease(chunking.id(), NOW.plusSeconds(10), NOW.plusSeconds(310));
            boolean afterExpiry = repository.tryLease(chunking.id(), NOW.plusSeconds(301), NOW.plusSeconds(601));

            // then
            assertThat(first).isTrue();
            assertThat(whileHeld).isFalse();
            assertThat(afterExpiry).isTrue();
        }

        @Test
        void 풀린_임대는_곧바로_다시_얻을_수_있다() {
            // given
            GenerationChunking chunking = preparing();
            repository.tryLease(chunking.id(), NOW, NOW.plusSeconds(300));

            // when
            repository.releaseLease(chunking.id());

            // then
            assertThat(repository.tryLease(chunking.id(), NOW.plusSeconds(1), NOW.plusSeconds(301))).isTrue();
        }
    }

    @Nested
    class 마지막_판정 {

        private void chunkedWithTwoChunks() {
            preparing();
            repository.startWindows("c-1", 1, Status.TRANSCRIBING);
            repository.advance("c-1", 0, 1, "{}", 2, 10, Status.CHUNKED);
        }

        @Test
        void 청크가_끝날_때마다_완료_수를_올리고_갱신된_행을_돌려준다() {
            // given
            chunkedWithTwoChunks();

            // when
            GenerationChunking afterFirst = repository.chunkFinished("c-1");
            GenerationChunking afterSecond = repository.chunkFinished("c-1");

            // then
            assertThat(afterFirst.chunksDone()).isEqualTo(1);
            assertThat(afterSecond.chunksDone()).isEqualTo(2);
            assertThat(afterSecond.chunksTotal()).isEqualTo(2);
        }

        @Test
        void 청킹이_끝났고_모든_청크가_끝났을_때만_한_번_ALL_CHUNKS_DONE_이_된다() {
            // given
            chunkedWithTwoChunks();
            repository.chunkFinished("c-1");

            // when
            boolean early = repository.markAllChunksDone("c-1");
            repository.chunkFinished("c-1");
            boolean done = repository.markAllChunksDone("c-1");
            boolean again = repository.markAllChunksDone("c-1");

            // then
            assertThat(early).isFalse();
            assertThat(done).isTrue();
            assertThat(again).isFalse();
            assertThat(repository.find("job-1", "file-1").orElseThrow().status()).isEqualTo(Status.ALL_CHUNKS_DONE);
        }

        @Test
        void 청킹_중에는_완료_수가_만든_수와_같아도_ALL_CHUNKS_DONE_이_되지_않는다() {
            // given — 첫 청크가 다음 창 도착 전에 끝나는 경우
            preparing();
            repository.startWindows("c-1", 2, Status.TRANSCRIBING);
            repository.advance("c-1", 0, 1, "{}", 1, 5, Status.CHUNKING);
            repository.chunkFinished("c-1");

            // when
            boolean done = repository.markAllChunksDone("c-1");

            // then
            assertThat(done).isFalse();
        }

        @Test
        void 마무리는_ALL_CHUNKS_DONE_에서_한_번만_선점하고_끝나면_FINALIZED_다() {
            // given
            chunkedWithTwoChunks();
            repository.chunkFinished("c-1");
            repository.chunkFinished("c-1");
            repository.markAllChunksDone("c-1");

            // when
            boolean claimed = repository.claimFinalizing("c-1");
            boolean claimedAgain = repository.claimFinalizing("c-1");
            boolean finalized = repository.markFinalized("c-1");

            // then
            assertThat(claimed).isTrue();
            assertThat(claimedAgain).isFalse();
            assertThat(finalized).isTrue();
            GenerationChunking found = repository.find("job-1", "file-1").orElseThrow();
            assertThat(found.status()).isEqualTo(Status.FINALIZED);
            assertThat(found.finalizedAt()).isNotNull();
        }

        @Test
        void 파일_실패는_끝나지_않은_파일에만_기록한다() {
            // given
            preparing();

            // when
            boolean failed = repository.markFailed("c-1", "TRANSCRIPTION_EMPTY", "전사 결과가 비어 있습니다.");
            boolean again = repository.markFailed("c-1", "UNKNOWN", "다른 사유");

            // then
            assertThat(failed).isTrue();
            assertThat(again).isFalse();
            GenerationChunking found = repository.find("job-1", "file-1").orElseThrow();
            assertThat(found.status()).isEqualTo(Status.FAILED);
            assertThat(found.failureCode()).isEqualTo("TRANSCRIPTION_EMPTY");
            assertThat(found.errorMessage()).isEqualTo("전사 결과가 비어 있습니다.");
        }
    }
}
