package kr.moondeuk.api.review.workbench.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.time.Instant;
import java.util.List;

import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import kr.moondeuk.api.review.generation.domain.staged.ChunkOutcome;
import kr.moondeuk.api.review.generation.domain.staged.ChunkOutcome.ChunkStatus;
import kr.moondeuk.api.review.generation.domain.staged.ChunkOutcome.Concept;
import kr.moondeuk.api.review.topic.domain.KnowledgeType;
import kr.moondeuk.api.review.workbench.domain.staged.TrackCompareRun;
import kr.moondeuk.api.review.workbench.domain.staged.TrackCompareRun.ChunkPair;

// 트랙 비교 실행을 <outputDir>/track-compare-<runId>.json 으로 저장·복원(DEV-630) — 재기동 후에도 지난 비교를 연다.
class TrackCompareRunFileStoreTest {

    @TempDir
    Path tempDir;

    private static TrackCompareRun completedRun(String runId, Instant createdAt) {
        ChunkOutcome off = new ChunkOutcome(1, ChunkStatus.COMPLETED, null, null, "제목", "목표",
                List.of(new Concept(1, "TCP", "연결형")), List.of(), 0, List.of(), List.of(), 3L);
        ChunkOutcome on = new ChunkOutcome(1, ChunkStatus.COMPLETED, null, null, "제목", "목표",
                List.of(new Concept(1, "TCP", "연결형 | 분류: 전송 계층")), List.of(), 0, List.of(), List.of(), 4L,
                KnowledgeType.FACT, "용어 정의");
        return TrackCompareRun.start(runId, "member-1", "file-1", "강의.pdf", "라벨", createdAt)
                .withChunking(true, 1)
                .withPair(new ChunkPair(1, "청크 하나", List.of(1, 2), off, on))
                .completed(createdAt.plusSeconds(60));
    }

    @Nested
    class 저장_복원 {

        @Test
        void 저장한_실행을_복원한다() {
            TrackCompareRunFileStore store = new TrackCompareRunFileStore(tempDir.resolve("runs").toString());
            TrackCompareRun run = completedRun("cmp-1", Instant.parse("2026-10-21T00:00:00Z"));

            store.save(run);

            assertThat(store.load("cmp-1")).get().usingRecursiveComparison().isEqualTo(run);
        }

        @Test
        void runId에_경로_문자가_있으면_empty() {
            TrackCompareRunFileStore store = new TrackCompareRunFileStore(tempDir.toString());

            assertThat(store.load("../x")).isEmpty();
            assertThat(store.load("a/b")).isEmpty();
            assertThat(store.load(null)).isEmpty();
            assertThat(store.load("missing")).isEmpty();
        }

        @Test
        void 실행_목록은_회원_것만_최신순이다() {
            TrackCompareRunFileStore store = new TrackCompareRunFileStore(tempDir.toString());
            store.save(completedRun("old", Instant.parse("2026-10-20T00:00:00Z")));
            store.save(completedRun("new", Instant.parse("2026-10-21T00:00:00Z")));

            assertThat(store.list("member-1", 50)).extracting(TrackCompareRun::runId).containsExactly("new", "old");
            assertThat(store.list("someone-else", 50)).isEmpty();
            assertThat(store.list("member-1", 1)).hasSize(1);
        }
    }
}
