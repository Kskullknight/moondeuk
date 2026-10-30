package kr.moondeuk.api.review.workbench.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;

import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import kr.moondeuk.api.review.generation.application.dto.LlmCallRecord;
import kr.moondeuk.api.review.generation.application.staged.StagedModels;
import kr.moondeuk.api.review.generation.application.staged.StagedOptions;
import kr.moondeuk.api.review.generation.application.staged.StagedPrompts;
import kr.moondeuk.api.review.generation.domain.staged.ChunkOutcome;
import kr.moondeuk.api.review.generation.domain.staged.ChunkOutcome.ChunkStatus;
import kr.moondeuk.api.review.generation.domain.staged.ChunkOutcome.Concept;
import kr.moondeuk.api.review.generation.domain.staged.ChunkOutcome.FilterVerdict;
import kr.moondeuk.api.review.generation.domain.staged.ChunkOutcome.GeneratedQuiz;
import kr.moondeuk.api.review.workbench.domain.staged.StagedRun;
import kr.moondeuk.api.review.workbench.domain.staged.StagedRun.ChunkText;
import kr.moondeuk.api.review.workbench.domain.staged.StagedRun.Chunking;
import kr.moondeuk.api.review.workbench.domain.staged.StagedRun.Settings;
import kr.moondeuk.api.review.generation.domain.staged.StagedTranscription;
import kr.moondeuk.api.review.generation.domain.staged.StagedTranscription.Window;

// 단계 파이프라인 실행을 API 응답 형태 JSON 으로 저장·복원 — 재기동 후에도 runId 로 지난 실행을 연다. 파일명은 runId 라
// 경로 문자가 든 runId 는 읽지 않는다.
class StagedRunFileStoreTest {

    @TempDir
    Path tempDir;

    private static StagedRun completedRun() {
        Settings settings = new Settings(StagedOptions.of(5, 1, 90.0, 3000, 200, 10, 2, 2, 2, 2),
                new StagedModels("t", "c", "g", "f"), new StagedPrompts("ts", "페이지 {n}장", "cs", "cu", "gs", "gu", "fs", "fu"));
        StagedTranscription transcription = new StagedTranscription(
                List.of(new Window(1, 5, 10, false, 3L), new Window(5, 9, 0, true, 2L)), "전사본", 3, 5L,
                List.of(new LlmCallRecord("transcribe", 1, "t", 10, 5, 3L), new LlmCallRecord("transcribe", 2, "t", 10, 0, 2L)));
        Chunking chunking = new Chunking(4, 0.5, 90.0, List.of(0.1, 0.6, 0.2), List.of(1),
                List.of(new ChunkText(1, 20, 0, 2, "청크 하나"), new ChunkText(2, 20, 2, 4, "청크 둘")));
        ChunkOutcome done = new ChunkOutcome(1, ChunkStatus.COMPLETED, null, null, "제목", "목표",
                List.of(new Concept(1, "TCP", "연결형")),
                List.of(new GeneratedQuiz("q1", "a", List.of("a", "b", "c", "d"), 1, false),
                        new GeneratedQuiz("q2", "a", List.of("a", "b", "c", "d"), null, true)), 1,
                List.of(new FilterVerdict(1, true, "ok", null), new FilterVerdict(2, false, "A5", null)),
                List.of(new LlmCallRecord("concept", 1, "c", 10, 5, 1L), new LlmCallRecord("generate", 1, "g", 10, 5, 1L),
                        new LlmCallRecord("filter", 1, "f", 10, 5, 1L)), 7L);
        ChunkOutcome failed = new ChunkOutcome(2, ChunkStatus.FAILED, "generate", "QuizJsonParseException: syntax", "제목2", "목표2",
                List.of(new Concept(1, "UDP", "비연결형")), List.of(), 0, List.of(),
                List.of(new LlmCallRecord("concept", 2, "c", 10, 5, 1L)), 4L);
        return StagedRun.start("run-staged-1", "member-9", "file-1", "라벨", settings, Instant.parse("2026-10-15T00:00:00Z"))
                .withTranscription(transcription)
                .withChunking(chunking)
                .withChunk(done)
                .withChunk(failed)
                .completed(Instant.parse("2026-10-15T00:01:00Z"));
    }

    @Nested
    class 저장_복원 {

        @Test
        void 지식_유형_필드가_없는_옛_실행_파일도_복원한다() throws Exception {
            // given — DEV-630 이전 형식: settings.router·models.route·chunks[].knowledgeType·routeReason 이 없다
            StagedRunFileStore store = new StagedRunFileStore(tempDir.toString());
            Path saved = store.save(completedRun());
            ObjectMapper mapper = new ObjectMapper();
            ObjectNode root = (ObjectNode) mapper.readTree(Files.readString(saved));
            ((ObjectNode) root.get("settings")).remove("router");
            ((ObjectNode) root.get("settings").get("models")).remove("route");
            root.get("chunks").forEach(chunk -> ((ObjectNode) chunk).remove(List.of("knowledgeType", "routeReason")));
            Files.writeString(saved, mapper.writeValueAsString(root));

            // when
            StagedRun loaded = store.load("run-staged-1").orElseThrow();

            // then
            assertThat(loaded.settings().router()).isFalse();
            assertThat(loaded.settings().models().route()).isNull();
            assertThat(loaded.chunks()).extracting(ChunkOutcome::knowledgeType).containsOnlyNulls();
            assertThat(loaded.chunks()).hasSize(2);
        }

        @Test
        void 완료_실행을_staged_접두사_파일로_저장하고_같은_내용으로_되읽는다() throws Exception {
            // given — 아직 없는 하위 디렉터리
            Path outputDir = tempDir.resolve("runs/nested");
            StagedRunFileStore store = new StagedRunFileStore(outputDir.toString());
            StagedRun run = completedRun();

            // when
            Path saved = store.save(run);
            StagedRun loaded = store.load("run-staged-1").orElseThrow();

            // then — 파일명·응답 형태(quizzes·summary 포함)·왕복 동일
            assertThat(saved).isEqualTo(outputDir.resolve("staged-run-staged-1.json"));
            assertThat(Files.exists(saved)).isTrue();
            String text = Files.readString(saved);
            assertThat(text).contains("\"quizzes\"").contains("\"summary\"").contains("\"createdAt\"")
                    .contains("2026-10-15T00:00:00Z");
            assertThat(loaded).usingRecursiveComparison().isEqualTo(run);
            assertThat(loaded.quizzes()).hasSize(1);
            assertThat(loaded.summary().kept()).isEqualTo(1);
        }

        @Test
        void 경로_문자가_든_runId_는_읽지_않는다() {
            // given
            StagedRunFileStore store = new StagedRunFileStore(tempDir.toString());

            // when & then
            assertThat(store.load("../x")).isEmpty();
            assertThat(store.load("a/b")).isEmpty();
            assertThat(store.load("")).isEmpty();
            assertThat(store.load(null)).isEmpty();
            assertThat(store.load("missing-run")).isEmpty();
        }
    }
}
