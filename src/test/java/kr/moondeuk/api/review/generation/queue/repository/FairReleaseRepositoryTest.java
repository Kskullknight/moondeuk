package kr.moondeuk.api.review.generation.queue.repository;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import kr.moondeuk.api.review.generation.queue.domain.GenerationBatch;
import kr.moondeuk.api.review.generation.queue.domain.GenerationChunk;
import kr.moondeuk.api.review.generation.queue.domain.GenerationChunking;
import kr.moondeuk.api.review.generation.queue.domain.GenerationWindow;
import kr.moondeuk.api.review.generation.queue.repository.FairReleaseRepository.Stage;
import kr.moondeuk.api.review.generation.queue.repository.FairReleaseRepository.Unit;
import kr.moondeuk.api.support.AbstractPersistenceTest;

// 번갈아 내보내기의 장부 — 큐에는 퀴즈 생성 작업마다 정해진 수만 세우고 나머지 단위는 행으로 큐 밖에 둔다.
// 규칙은 단계(파일 준비·전사·개념·생성·필터)마다 같고, 테이블·상태·두 시각 컬럼만 다르다.
class FairReleaseRepositoryTest extends AbstractPersistenceTest {

    @Autowired
    FairReleaseRepository repository;

    @Autowired
    GenerationWindowRepository windows;

    @Autowired
    GenerationChunkingRepository chunkings;

    @Autowired
    GenerationChunkRepository chunks;

    @Autowired
    GenerationBatchRepository batches;

    private static GenerationWindow window(String id, int index) {
        return GenerationWindow.pending(id, "job-1", "file-1", index, index * 5 + 1, index * 5 + 5, "k" + index);
    }

    @Nested
    class 전사_창 {

        @Test
        void 큐에_선_단위가_없으면_큐_밖_단위를_먼저_만든_순서로_하나만_세운다() {
            // given
            windows.insertAll(List.of(window("w-1", 1), window("w-0", 0), window("w-2", 2)));

            // when
            List<Unit> first = repository.release(Stage.TRANSCRIBE, "job-1", 1);
            List<Unit> again = repository.release(Stage.TRANSCRIBE, "job-1", 1);

            // then — 이미 하나 서 있으면 더 세우지 않는다
            assertThat(first).containsExactly(new Unit("w-0", "job-1", "file-1"));
            assertThat(again).isEmpty();
            assertThat(windows.findById("w-0").orElseThrow().publishedAt()).isNotNull();
            assertThat(windows.findById("w-1").orElseThrow().publishedAt()).isNull();
            assertThat(repository.inLine(Stage.TRANSCRIBE, "job-1")).extracting(Unit::id).containsExactly("w-0");
        }

        @Test
        void 워커가_단위를_꺼내면_다음_단위를_세울_자리가_난다() {
            // given
            windows.insertAll(List.of(window("w-0", 0), window("w-1", 1)));
            repository.release(Stage.TRANSCRIBE, "job-1", 1);

            // when
            boolean started = repository.markStarted(Stage.TRANSCRIBE, "w-0").isPresent();
            boolean startedAgain = repository.markStarted(Stage.TRANSCRIBE, "w-0").isPresent();
            List<Unit> next = repository.release(Stage.TRANSCRIBE, "job-1", 1);

            // then — 꺼낸 단위는 아직 PENDING 이지만 큐에 선 단위로 치지 않는다
            assertThat(started).isTrue();
            assertThat(startedAgain).isFalse();
            assertThat(windows.findById("w-0").orElseThrow().startedAt()).isNotNull();
            assertThat(next).extracting(Unit::id).containsExactly("w-1");
        }

        @Test
        void 세울_수가_0_이면_큐_밖_단위를_전부_세운다() {
            // given
            windows.insertAll(List.of(window("w-0", 0), window("w-1", 1), window("w-2", 2)));

            // when
            List<Unit> released = repository.release(Stage.TRANSCRIBE, "job-1", 0);

            // then
            assertThat(released).extracting(Unit::id).containsExactly("w-0", "w-1", "w-2");
            assertThat(repository.release(Stage.TRANSCRIBE, "job-1", 0)).isEmpty();
        }

        @Test
        void 다른_퀴즈_생성_작업의_단위는_세지도_세우지도_않는다() {
            // given — job-1 은 창 하나가 큐에 서 있다
            windows.insertAll(List.of(window("w-0", 0), window("w-1", 1),
                    GenerationWindow.pending("x-0", "job-2", "file-9", 0, 1, 5, "k")));
            repository.release(Stage.TRANSCRIBE, "job-1", 1);

            // when
            List<Unit> other = repository.release(Stage.TRANSCRIBE, "job-2", 1);

            // then
            assertThat(other).extracting(Unit::id).containsExactly("x-0");
            assertThat(windows.findById("w-1").orElseThrow().publishedAt()).isNull();
        }

        @Test
        void 끝난_단위와_이미_꺼낸_단위는_큐_밖_단위가_아니다() {
            // given — w-0 은 구버전이 세운 창(세운 시각 없이 메시지만 큐에 있다)을 워커가 꺼낸 상태
            windows.insertAll(List.of(window("w-0", 0), window("w-1", 1)));
            repository.markStarted(Stage.TRANSCRIBE, "w-0");
            windows.markFailed("w-1", "빈 창");

            // when
            List<Unit> released = repository.release(Stage.TRANSCRIBE, "job-1", 1);

            // then — 꺼낼 때 세운 시각도 함께 채워 다시 세우지 않는다
            assertThat(released).isEmpty();
            assertThat(windows.findById("w-0").orElseThrow().publishedAt()).isNotNull();
            assertThat(repository.jobsWithHeld(Stage.TRANSCRIBE, 1000)).doesNotContain("job-1");
        }

        @Test
        void 큐_밖_단위가_남은_퀴즈_생성_작업을_찾는다() {
            // given
            windows.insertAll(List.of(window("w-0", 0), window("w-1", 1)));
            repository.release(Stage.TRANSCRIBE, "job-1", 1);

            // when — w-1 이 아직 큐 밖
            List<String> jobs = repository.jobsWithHeld(Stage.TRANSCRIBE, 1000);

            // then
            assertThat(jobs).contains("job-1");
        }
    }

    @Nested
    class 다른_단계 {

        @Test
        void 파일_준비는_준비_중인_파일을_하나씩_세운다() {
            // given
            chunkings.insert(GenerationChunking.preparing("c-1", "job-1", "file-1"));
            chunkings.insert(GenerationChunking.preparing("c-2", "job-1", "file-2"));

            // when
            List<Unit> first = repository.release(Stage.PREPARE, "job-1", 1);
            repository.markStarted(Stage.PREPARE, first.get(0).id());
            List<Unit> second = repository.release(Stage.PREPARE, "job-1", 1);

            // then — 메시지는 파일 ID 로 만든다
            assertThat(first).hasSize(1);
            assertThat(second).hasSize(1);
            assertThat(List.of(first.get(0).fileId(), second.get(0).fileId())).containsExactlyInAnyOrder("file-1", "file-2");
            assertThat(repository.jobsWithHeld(Stage.PREPARE, 1000)).doesNotContain("job-1");
        }

        @Test
        void 개념은_개념을_기다리는_청크를_순번대로_하나씩_세운다() {
            // given
            chunks.insertAll(List.of(GenerationChunk.pending("ch-2", "job-1", "file-1", 2, "t", "[]"),
                    GenerationChunk.pending("ch-1", "job-1", "file-1", 1, "t", "[]")));

            // when
            List<Unit> first = repository.release(Stage.CONCEPT, "job-1", 1);
            repository.markStarted(Stage.CONCEPT, "ch-1");
            List<Unit> second = repository.release(Stage.CONCEPT, "job-1", 1);

            // then
            assertThat(first).extracting(Unit::id).containsExactly("ch-1");
            assertThat(second).extracting(Unit::id).containsExactly("ch-2");
        }

        @Test
        void 묶음은_생성과_필터를_따로_센다() {
            // given — b-0 은 생성이 끝나 필터를 기다리고 b-1 은 생성을 기다린다
            batches.insertAll(List.of(GenerationBatch.pending("b-0", "ch-1", "job-1", "file-1", 0, "[]"),
                    GenerationBatch.pending("b-1", "ch-1", "job-1", "file-1", 1, "[]")));
            repository.release(Stage.GENERATE, "job-1", 1);
            repository.markStarted(Stage.GENERATE, "b-0");
            batches.markGenerated("b-0", "[]", 0);

            // when
            List<Unit> generate = repository.release(Stage.GENERATE, "job-1", 1);
            List<Unit> filter = repository.release(Stage.FILTER, "job-1", 1);
            List<Unit> filterAgain = repository.release(Stage.FILTER, "job-1", 1);

            // then — 생성 단계에서 꺼낸 기록이 필터 단계의 자리를 막지 않는다
            assertThat(generate).extracting(Unit::id).containsExactly("b-1");
            assertThat(filter).extracting(Unit::id).containsExactly("b-0");
            assertThat(filterAgain).isEmpty();
            assertThat(repository.markStarted(Stage.FILTER, "b-0")).isPresent();
        }
    }
}
