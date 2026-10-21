package kr.moondeuk.api.review.workbench.domain.staged;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.util.List;

import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import kr.moondeuk.api.review.generation.domain.staged.ChunkOutcome;
import kr.moondeuk.api.review.generation.application.staged.StagedModels;
import kr.moondeuk.api.review.generation.application.staged.StagedOptions;
import kr.moondeuk.api.review.generation.application.staged.StagedPrompts;
import kr.moondeuk.api.review.generation.domain.staged.ChunkOutcome.ChunkStatus;
import kr.moondeuk.api.review.generation.domain.staged.ChunkOutcome.Concept;
import kr.moondeuk.api.review.generation.domain.staged.ChunkOutcome.FilterVerdict;
import kr.moondeuk.api.review.generation.domain.staged.ChunkOutcome.GeneratedQuiz;
import kr.moondeuk.api.review.workbench.domain.staged.StagedRun.ChunkText;
import kr.moondeuk.api.review.workbench.domain.staged.StagedRun.Chunking;
import kr.moondeuk.api.review.workbench.domain.staged.StagedRun.FinalQuiz;
import kr.moondeuk.api.review.workbench.domain.staged.StagedRun.Settings;
import kr.moondeuk.api.review.workbench.domain.staged.StagedRun.StagedStatus;
import kr.moondeuk.api.review.workbench.domain.staged.StagedRun.Summary;

// 단계 파이프라인 실행 레코드 — 불변, 전이는 새 인스턴스. 통과 문항은 COMPLETED 청크의 keep 만 청크 순·생성 순으로 모은다.
class StagedRunTest {

    private static final Instant NOW = Instant.parse("2026-10-15T00:00:00Z");
    private static final Settings SETTINGS = new Settings(StagedOptions.defaults(),
            new StagedModels("t", "c", "g", "f"), new StagedPrompts("ts", "tu", "cs", "cu", "gs", "gu", "fs", "fu"));

    private static StagedRun started() {
        return StagedRun.start("run-1", "m", "f", "라벨", SETTINGS, NOW);
    }

    private static Chunking chunking(int count) {
        List<ChunkText> chunks = new java.util.ArrayList<>();
        for (int i = 1; i <= count; i++) {
            chunks.add(new ChunkText(i, 10, i - 1, i, "청크 " + i));
        }
        return new Chunking(count, 0.5, 95, List.of(0.1, 0.2), List.of(0, 1), chunks);
    }

    private static GeneratedQuiz quiz(String question, Integer conceptIndex) {
        return new GeneratedQuiz(question, "정답", List.of("정답", "오답1", "오답2", "오답3"), conceptIndex, false);
    }

    private static ChunkOutcome outcome(int index, ChunkStatus status, List<Concept> concepts,
                                        List<GeneratedQuiz> generated, int dropped, List<FilterVerdict> verdicts) {
        return new ChunkOutcome(index, status, null, null, "제목", "목표", concepts, generated, dropped, verdicts, List.of(), 1L);
    }

    // 청크1 COMPLETED(keep·drop·근거 미매칭), 청크2 FAILED(문항 1개 — 집계 제외), 청크3 COMPLETED(판정 없음 → keep)
    private static StagedRun threeChunks() {
        return started().withChunking(chunking(3))
                .withChunk(outcome(1, ChunkStatus.COMPLETED, List.of(new Concept(1, "TCP", "연결형")),
                        List.of(quiz("q1", 1), quiz("q2", 1), quiz("q5", 1)), 1,
                        List.of(new FilterVerdict(1, true, "ok", null), new FilterVerdict(2, false, "A5", null),
                                new FilterVerdict(3, true, "ok", 50).asUnmatched())))
                .withChunk(new ChunkOutcome(2, ChunkStatus.FAILED, "filter", "boom", "제목", "목표",
                        List.of(new Concept(1, "UDP", "비연결형")), List.of(quiz("q3", 1)), 0, List.of(), List.of(), 1L))
                .withChunk(outcome(3, ChunkStatus.COMPLETED, List.of(new Concept(1, "IP", "주소")),
                        List.of(quiz("q4", 9)), 2, List.of()));
    }

    @Nested
    class 전이 {

        @Test
        void 시작_상태는_RUNNING_이고_단계_산출물은_비어_있다() {
            // given & when
            StagedRun run = started();

            // then
            assertThat(run.status()).isEqualTo(StagedStatus.RUNNING);
            assertThat(run.transcription()).isNull();
            assertThat(run.chunking()).isNull();
            assertThat(run.chunks()).isEmpty();
            assertThat(run.createdAt()).isEqualTo(NOW);
            assertThat(run.finishedAt()).isNull();
            assertThat(run.label()).isEqualTo("라벨");
            assertThat(run.settings()).isEqualTo(SETTINGS);
        }

        @Test
        void 청킹_반영_시_청크_수만큼_RUNNING_결과를_만든다() {
            // given & when
            StagedRun run = started().withChunking(chunking(3));

            // then
            assertThat(run.chunks()).hasSize(3);
            assertThat(run.chunks()).extracting(ChunkOutcome::index).containsExactly(1, 2, 3);
            assertThat(run.chunks()).extracting(ChunkOutcome::status).containsOnly(ChunkStatus.RUNNING);
        }

        @Test
        void 청크_결과는_같은_번호를_교체하고_없는_번호는_거부한다() {
            // given
            StagedRun run = started().withChunking(chunking(2));
            ChunkOutcome done = outcome(2, ChunkStatus.SKIPPED, List.of(), List.of(), 0, List.of());

            // when
            StagedRun updated = run.withChunk(done);

            // then — 순서 보존, 1번은 그대로 RUNNING
            assertThat(updated.chunks()).extracting(ChunkOutcome::index).containsExactly(1, 2);
            assertThat(updated.chunks().get(0).status()).isEqualTo(ChunkStatus.RUNNING);
            assertThat(updated.chunks().get(1).status()).isEqualTo(ChunkStatus.SKIPPED);

            // when & then
            assertThatThrownBy(() -> run.withChunk(outcome(5, ChunkStatus.COMPLETED, List.of(), List.of(), 0, List.of())))
                    .isInstanceOf(IllegalArgumentException.class);
        }

        @Test
        void 완료_실패_저장오류_전이() {
            // given
            StagedRun run = started();
            Instant later = NOW.plusSeconds(10);

            // when
            StagedRun completed = run.completed(later);
            StagedRun failed = run.failed("TranscriptionEmptyException: 없음", later);
            StagedRun persistFailed = completed.withPersistError("disk");

            // then
            assertThat(completed.status()).isEqualTo(StagedStatus.COMPLETED);
            assertThat(completed.finishedAt()).isEqualTo(later);
            assertThat(failed.status()).isEqualTo(StagedStatus.FAILED);
            assertThat(failed.error()).contains("TranscriptionEmptyException");
            assertThat(persistFailed.persistError()).isEqualTo("disk");
            assertThat(persistFailed.status()).isEqualTo(StagedStatus.COMPLETED);
        }
    }

    @Nested
    class 집계 {

        @Test
        void 통과_문항은_COMPLETED_청크의_keep_만_청크_순으로_모은다() {
            // given
            StagedRun run = threeChunks();

            // when
            List<FinalQuiz> quizzes = run.quizzes();

            // then — 청크1 q1(keep) + 청크3 q4(판정 없음 → keep). 청크2 는 FAILED 라 제외, q2 는 drop
            assertThat(quizzes).hasSize(2);
            assertThat(quizzes.get(0).chunkIndex()).isEqualTo(1);
            assertThat(quizzes.get(0).question()).isEqualTo("q1");
            assertThat(quizzes.get(0).conceptIndex()).isEqualTo(1);
            assertThat(quizzes.get(0).conceptName()).isEqualTo("TCP");
            assertThat(quizzes.get(1).chunkIndex()).isEqualTo(3);
            assertThat(quizzes.get(1).question()).isEqualTo("q4");
            assertThat(quizzes.get(1).conceptIndex()).isEqualTo(9);
            assertThat(quizzes.get(1).conceptName()).isNull();
        }

        @Test
        void 요약은_상태별_청크_수와_생성_통과_제거_정제를_센다() {
            // given
            StagedRun run = threeChunks();

            // when
            Summary summary = run.summary();

            // then — generated 는 COMPLETED 청크 합(3+1), removed 는 generated(4) − kept(2)(필터 탈락 1 + 근거 미매칭 1),
            // dropped 는 전 청크 합(1+0+2), overflow 0, unmatched 1
            assertThat(summary).isEqualTo(new Summary(3, 2, 1, 0, 4, 2, 2, 3, 0, 1));
        }

        @Test
        void 소유자_검사() {
            // given
            StagedRun run = started();

            // when & then
            assertThat(run.isOwnedBy("m")).isTrue();
            assertThat(run.isOwnedBy("other")).isFalse();
        }
    }
}
