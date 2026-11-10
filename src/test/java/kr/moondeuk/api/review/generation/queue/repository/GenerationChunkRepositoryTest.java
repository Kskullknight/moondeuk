package kr.moondeuk.api.review.generation.queue.repository;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import kr.moondeuk.api.review.generation.queue.domain.GenerationChunk;
import kr.moondeuk.api.review.generation.queue.domain.GenerationChunk.Status;
import kr.moondeuk.api.support.AbstractPersistenceTest;

// 청크 하나 = 주제 하나(DEV-694) — 개념 워커가 PENDING 을 CONCEPTED(묶음 수 확정)·SKIPPED·COMPLETED(단어장)·FAILED 로 바꾸고,
// 필터 워커가 묶음이 끝날 때마다 batches_done 을 올려 "마지막 묶음"을 한 번만 COMPLETED 로 만든다.
class GenerationChunkRepositoryTest extends AbstractPersistenceTest {

    @Autowired
    GenerationChunkRepository repository;

    private static GenerationChunk pending(String id, int seq) {
        return GenerationChunk.pending(id, "job-1", "file-1", seq, "본문 " + seq, "[{\"index\":0}]");
    }

    @Nested
    class 저장과_조회 {

        @Test
        void 저장한_청크를_ID_로_그리고_파일의_순서대로_되찾는다() {
            // given
            repository.insertAll(List.of(pending("ch-2", 2), pending("ch-1", 1)));

            // when
            GenerationChunk found = repository.findById("ch-1").orElseThrow();
            List<GenerationChunk> ofFile = repository.findAllByFile("job-1", "file-1");

            // then
            assertThat(found.status()).isEqualTo(Status.PENDING);
            assertThat(found.text()).isEqualTo("본문 1");
            assertThat(found.sentencesJson()).isEqualTo("[{\"index\":0}]");
            assertThat(found.batchesTotal()).isZero();
            assertThat(ofFile).extracting(GenerationChunk::seq).containsExactly(1, 2);
        }
    }

    // 진행률(QueueProgress)은 메시지마다 불린다 — 본문(text·sentences_json·vocab_json) 없이 상태·묶음 카운터별 개수만 읽는다(DEV-705)
    @Nested
    class 진행률_집계 {

        @Test
        void 잡의_청크를_파일_상태_묶음_카운터별_개수로_묶어_돌려준다() {
            // given — file-1: 끝난 청크 2(COMPLETED·SKIPPED), 개념 뒤 묶음 3개 중 1개 끝 1, 개념 뒤 묶음 2개 중 1개 끝 2, 대기 1 / file-2: 대기 1
            repository.insertAll(List.of(pending("ch-1", 1), pending("ch-2", 2), pending("ch-3", 3), pending("ch-4", 4),
                    pending("ch-5", 5), pending("ch-6", 6)));
            repository.insertAll(List.of(GenerationChunk.pending("ch-x", "job-1", "file-2", 1, "다른 파일", "[]"),
                    GenerationChunk.pending("ch-y", "job-2", "file-1", 1, "다른 잡", "[]")));
            repository.markConcepted("ch-1", "A", null, "FACT", null, 1);
            repository.batchFinished("ch-1", false);
            repository.completeIfAllBatches("ch-1");
            repository.markSkipped("ch-2", "목차", null, "FACT", null);
            repository.markConcepted("ch-3", "B", null, "FACT", null, 3);
            repository.batchFinished("ch-3", false);
            repository.markConcepted("ch-4", "C", null, "FACT", null, 2);
            repository.batchFinished("ch-4", true);
            repository.markConcepted("ch-5", "D", null, "FACT", null, 2);
            repository.batchFinished("ch-5", false);

            // when
            List<GenerationChunkRepository.ProgressGroup> groups = repository.progressGroupsByJob("job-1");

            // then
            assertThat(groups).containsExactlyInAnyOrder(
                    new GenerationChunkRepository.ProgressGroup("file-1", Status.COMPLETED, 1, 1, 1),
                    new GenerationChunkRepository.ProgressGroup("file-1", Status.SKIPPED, 0, 0, 1),
                    new GenerationChunkRepository.ProgressGroup("file-1", Status.CONCEPTED, 3, 1, 1),
                    new GenerationChunkRepository.ProgressGroup("file-1", Status.CONCEPTED, 2, 1, 2),
                    new GenerationChunkRepository.ProgressGroup("file-1", Status.PENDING, 0, 0, 1),
                    new GenerationChunkRepository.ProgressGroup("file-2", Status.PENDING, 0, 0, 1));
        }

        @Test
        void 집계는_파일_전체_조회와_같은_청크를_센다() {
            // given
            repository.insertAll(List.of(pending("ch-1", 1), pending("ch-2", 2), pending("ch-3", 3)));
            repository.markConcepted("ch-1", "A", null, "FACT", null, 4);
            repository.batchFinished("ch-1", true);
            repository.markFailed("ch-2", "concept", "오류");

            // when
            List<GenerationChunkRepository.ProgressGroup> groups = repository.progressGroupsByJob("job-1");
            List<GenerationChunk> all = repository.findAllByFile("job-1", "file-1");

            // then
            assertThat(groups.stream().mapToInt(GenerationChunkRepository.ProgressGroup::count).sum()).isEqualTo(all.size());
            for (GenerationChunk chunk : all) {
                assertThat(groups).contains(new GenerationChunkRepository.ProgressGroup(chunk.fileId(), chunk.status(),
                        chunk.batchesTotal(), chunk.batchesDone(), 1));
            }
        }
    }

    @Nested
    class 개념_단계 {

        @Test
        void 개념을_뽑으면_PENDING_에서_한_번만_CONCEPTED_가_되고_묶음_수와_주제_정보를_남긴다() {
            // given
            repository.insertAll(List.of(pending("ch-1", 1)));

            // when
            boolean first = repository.markConcepted("ch-1", "세포", "세포 구조 이해", "FACT", null, 3);
            boolean again = repository.markConcepted("ch-1", "다른", null, "FACT", null, 1);

            // then
            assertThat(first).isTrue();
            assertThat(again).isFalse();
            GenerationChunk found = repository.findById("ch-1").orElseThrow();
            assertThat(found.status()).isEqualTo(Status.CONCEPTED);
            assertThat(found.title()).isEqualTo("세포");
            assertThat(found.learningGoal()).isEqualTo("세포 구조 이해");
            assertThat(found.knowledgeType()).isEqualTo("FACT");
            assertThat(found.batchesTotal()).isEqualTo(3);
        }

        @Test
        void 개념이_없으면_SKIPPED_단어장은_묶음_없이_COMPLETED_로_끝난다() {
            // given
            repository.insertAll(List.of(pending("ch-1", 1), pending("ch-2", 2)));

            // when
            boolean skipped = repository.markSkipped("ch-1", "목차", null, "FACT", null);
            boolean vocab = repository.markVocab("ch-2", "apple ~ banana", null, "[{\"term\":\"apple\"}]", "단어 목록");

            // then
            assertThat(skipped).isTrue();
            assertThat(vocab).isTrue();
            assertThat(repository.findById("ch-1").orElseThrow().status()).isEqualTo(Status.SKIPPED);
            GenerationChunk v = repository.findById("ch-2").orElseThrow();
            assertThat(v.status()).isEqualTo(Status.COMPLETED);
            assertThat(v.knowledgeType()).isEqualTo("VOCAB");
            assertThat(v.vocabJson()).isEqualTo("[{\"term\":\"apple\"}]");
            assertThat(v.routeReason()).isEqualTo("단어 목록");
        }

        @Test
        void 실패는_끝나지_않은_청크에만_단계와_사유를_남긴다() {
            // given
            repository.insertAll(List.of(pending("ch-1", 1), pending("ch-2", 2)));
            repository.markSkipped("ch-2", "목차", null, "FACT", null);

            // when
            boolean failed = repository.markFailed("ch-1", "concept", "Bedrock 오류");
            boolean overSkipped = repository.markFailed("ch-2", "concept", "늦은 실패");

            // then
            assertThat(failed).isTrue();
            assertThat(overSkipped).isFalse();
            GenerationChunk found = repository.findById("ch-1").orElseThrow();
            assertThat(found.status()).isEqualTo(Status.FAILED);
            assertThat(found.stage()).isEqualTo("concept");
            assertThat(found.errorMessage()).isEqualTo("Bedrock 오류");
        }
    }

    @Nested
    class 묶음_카운터 {

        @Test
        void 묶음이_끝날_때마다_완료_실패_수를_올리고_갱신된_행을_돌려준다() {
            // given
            repository.insertAll(List.of(pending("ch-1", 1)));
            repository.markConcepted("ch-1", "세포", null, "FACT", null, 2);

            // when
            GenerationChunk afterFirst = repository.batchFinished("ch-1", false);
            GenerationChunk afterSecond = repository.batchFinished("ch-1", true);

            // then
            assertThat(afterFirst.batchesDone()).isEqualTo(1);
            assertThat(afterSecond.batchesDone()).isEqualTo(2);
            assertThat(afterSecond.batchesFailed()).isEqualTo(1);
        }

        @Test
        void 모든_묶음이_끝났을_때만_한_번_COMPLETED_가_된다() {
            // given
            repository.insertAll(List.of(pending("ch-1", 1)));
            repository.markConcepted("ch-1", "세포", null, "FACT", null, 2);
            repository.batchFinished("ch-1", false);

            // when
            boolean early = repository.completeIfAllBatches("ch-1");
            repository.batchFinished("ch-1", true);
            boolean done = repository.completeIfAllBatches("ch-1");
            boolean again = repository.completeIfAllBatches("ch-1");

            // then
            assertThat(early).isFalse();
            assertThat(done).isTrue();
            assertThat(again).isFalse();
            assertThat(repository.findById("ch-1").orElseThrow().status()).isEqualTo(Status.COMPLETED);
        }

        @Test
        void 모든_묶음이_실패하면_청크도_FAILED_로_끝난다() {
            // given
            repository.insertAll(List.of(pending("ch-1", 1)));
            repository.markConcepted("ch-1", "세포", null, "FACT", null, 1);
            repository.batchFinished("ch-1", true);

            // when
            boolean done = repository.completeIfAllBatches("ch-1");

            // then
            assertThat(done).isTrue();
            GenerationChunk found = repository.findById("ch-1").orElseThrow();
            assertThat(found.status()).isEqualTo(Status.FAILED);
            assertThat(found.stage()).isEqualTo("generate");
        }
    }
}
