package kr.moondeuk.api.review.generation.queue.repository;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import kr.moondeuk.api.review.generation.queue.domain.GenerationBatch;
import kr.moondeuk.api.review.generation.queue.domain.GenerationBatch.Status;
import kr.moondeuk.api.support.AbstractPersistenceTest;

// 개념 10개 묶음(DEV-694) — 생성 워커가 PENDING→GENERATED(생성 결과), 필터 워커가 GENERATED→DONE(판정·유지 수).
// 결과를 행에 남겨 재전달돼도 같은 결과로 이어 가고, 전이는 기대 상태에서만 일어난다.
class GenerationBatchRepositoryTest extends AbstractPersistenceTest {

    @Autowired
    GenerationBatchRepository repository;

    private static GenerationBatch pending(String id, String chunkId, int index) {
        return GenerationBatch.pending(id, chunkId, "job-1", "file-1", index, "[{\"conceptId\":\"k" + index + "\"}]");
    }

    @Nested
    class 저장과_조회 {

        @Test
        void 저장한_묶음을_ID_로_그리고_청크의_묶음_순서대로_되찾는다() {
            // given
            repository.insertAll(List.of(pending("b-1", "ch-1", 1), pending("b-0", "ch-1", 0),
                    pending("b-x", "ch-2", 0)));

            // when
            GenerationBatch found = repository.findById("b-0").orElseThrow();
            List<GenerationBatch> ofChunk = repository.findAllByChunk("ch-1");

            // then
            assertThat(found.status()).isEqualTo(Status.PENDING);
            assertThat(found.conceptsJson()).isEqualTo("[{\"conceptId\":\"k0\"}]");
            assertThat(found.generatedJson()).isNull();
            assertThat(ofChunk).extracting(GenerationBatch::id).containsExactly("b-0", "b-1");
        }
    }

    @Nested
    class 상태_전이 {

        @Test
        void 생성은_PENDING_에서_필터는_GENERATED_에서_한_번씩만_일어난다() {
            // given
            repository.insertAll(List.of(pending("b-0", "ch-1", 0)));

            // when
            boolean filteredTooEarly = repository.markDone("b-0", "[]", 0);
            boolean generated = repository.markGenerated("b-0", "[{\"q\":1}]", 2);
            boolean generatedAgain = repository.markGenerated("b-0", "[]", 0);
            boolean done = repository.markDone("b-0", "[{\"quiz\":1,\"keep\":true}]", 1);
            boolean doneAgain = repository.markDone("b-0", "[]", 0);

            // then
            assertThat(filteredTooEarly).isFalse();
            assertThat(generated).isTrue();
            assertThat(generatedAgain).isFalse();
            assertThat(done).isTrue();
            assertThat(doneAgain).isFalse();
            GenerationBatch found = repository.findById("b-0").orElseThrow();
            assertThat(found.status()).isEqualTo(Status.DONE);
            assertThat(found.generatedJson()).isEqualTo("[{\"q\":1}]");
            assertThat(found.dropped()).isEqualTo(2);
            assertThat(found.verdictsJson()).isEqualTo("[{\"quiz\":1,\"keep\":true}]");
            assertThat(found.kept()).isEqualTo(1);
        }

        @Test
        void 실패는_끝나지_않은_묶음에만_기록한다() {
            // given
            repository.insertAll(List.of(pending("b-0", "ch-1", 0), pending("b-1", "ch-1", 1)));
            repository.markGenerated("b-1", "[]", 0);
            repository.markDone("b-1", "[]", 0);

            // when
            boolean failed = repository.markFailed("b-0", "생성 실패");
            boolean overDone = repository.markFailed("b-1", "늦은 실패");

            // then
            assertThat(failed).isTrue();
            assertThat(overDone).isFalse();
            assertThat(repository.findById("b-0").orElseThrow().status()).isEqualTo(Status.FAILED);
            assertThat(repository.findById("b-0").orElseThrow().errorMessage()).isEqualTo("생성 실패");
        }
    }
}
