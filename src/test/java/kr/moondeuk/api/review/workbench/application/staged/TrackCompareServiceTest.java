package kr.moondeuk.api.review.workbench.application.staged;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNotNull;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.core.task.SyncTaskExecutor;

import kr.moondeuk.api.content.domain.Content;
import kr.moondeuk.api.content.repository.ContentRepository;
import kr.moondeuk.api.content.domain.FileType;
import kr.moondeuk.api.review.generation.application.GenerationModels;
import kr.moondeuk.api.review.generation.application.sentence.SentenceChunker;
import kr.moondeuk.api.review.generation.application.sentence.SentenceChunking;
import kr.moondeuk.api.review.generation.application.sentence.SentenceChunking.SentenceChunk;
import kr.moondeuk.api.review.generation.application.staged.RouteStage;
import kr.moondeuk.api.review.generation.application.staged.StagedChunkRunner;
import kr.moondeuk.api.review.generation.application.staged.StagedOptions;
import kr.moondeuk.api.review.generation.application.staged.StagedSourceText;
import kr.moondeuk.api.review.generation.domain.sentence.FragmentSplitter.Fragment;
import kr.moondeuk.api.review.generation.domain.staged.ChunkOutcome;
import kr.moondeuk.api.review.generation.domain.staged.ChunkOutcome.ChunkStatus;
import kr.moondeuk.api.review.generation.domain.staged.ChunkOutcome.Concept;
import kr.moondeuk.api.review.generation.domain.staged.ChunkOutcome.FilterVerdict;
import kr.moondeuk.api.review.generation.domain.staged.ChunkOutcome.GeneratedQuiz;
import kr.moondeuk.api.review.generation.domain.staged.VocabEntry;
import kr.moondeuk.api.review.topic.domain.KnowledgeType;
import kr.moondeuk.api.review.workbench.application.staged.TrackCompareService.StartTrackCompare;
import kr.moondeuk.api.review.workbench.domain.staged.TrackCompareRun;
import kr.moondeuk.api.review.workbench.domain.staged.TrackCompareRun.ChunkPair;
import kr.moondeuk.api.review.workbench.domain.staged.TrackCompareRun.Status;
import kr.moondeuk.api.review.workbench.domain.staged.TrackCompareRun.Summary;
import kr.moondeuk.api.review.workbench.infrastructure.TrackCompareChunkCache;
import kr.moondeuk.api.review.workbench.infrastructure.TrackCompareRunFileStore;
import kr.moondeuk.api.support.StagedPromptsSupport;
import kr.moondeuk.api.support.TrackPromptsSupport;

// 트랙 비교 실행(DEV-630) — 같은 청크를 라우터 off(현행)·on(트랙) 두 번 돌려 나란히 담는다. 전사·청킹은 캐시 재사용.
// 러너는 목: off 는 routing=null, on 은 routing≠null 로 부른다는 계약만 본다(러너 내부는 StagedChunkRunnerTest 몫).
class TrackCompareServiceTest {

    private static final String MEMBER = "member-1";
    private static final Content MD = Content.create("md-1", MEMBER, "노트.md", FileType.MD, 10L, "s3://md");
    private static final Instant NOW = Instant.parse("2026-10-21T00:00:00Z");

    @TempDir
    Path tempDir;

    private ContentRepository contentRepository;
    private StagedSourceText sourceText;
    private SentenceChunker chunker;
    private StagedChunkRunner runner;
    private TrackCompareRegistry registry;
    private TrackCompareService service;

    @BeforeEach
    void setUp() {
        contentRepository = mock(ContentRepository.class);
        sourceText = mock(StagedSourceText.class);
        chunker = mock(SentenceChunker.class);
        runner = mock(StagedChunkRunner.class);
        registry = new TrackCompareRegistry();
        when(contentRepository.findById("md-1")).thenReturn(Optional.of(MD));
        when(sourceText.read(any(), any(), any(), anyString())).thenReturn("문장 1. 문장 2.");
        when(chunker.chunk(anyList(), any())).thenReturn(chunking(2));
        service = new TrackCompareService(contentRepository, sourceText, chunker, runner,
                StagedPromptsSupport.realDefaults(), TrackPromptsSupport.realDefaults(),
                new TrackCompareChunkCache(tempDir.toString()), registry,
                new TrackCompareRunFileStore(tempDir.toString()), new GenerationModels("m-gen", "m-title"), "m-tr",
                new SyncTaskExecutor(), Clock.fixed(NOW, ZoneOffset.UTC));
    }

    // 청크 n 개 — 청크마다 문장 1개, 쪽 라벨 p<i>
    private static SentenceChunking chunking(int chunks) {
        List<Fragment> sentences = new ArrayList<>();
        List<SentenceChunk> result = new ArrayList<>();
        for (int i = 0; i < chunks; i++) {
            sentences.add(new Fragment(i, 0, "p" + (i + 1), "문장 " + (i + 1)));
            result.add(new SentenceChunk(i + 1, i, i + 1, 4, List.of(0), "청크 " + (i + 1)));
        }
        return new SentenceChunking(sentences, new double[0], 0, null, result, StagedOptions.defaults().chunk());
    }

    private static ChunkOutcome outcome(int index, ChunkStatus status, KnowledgeType type, String reason, int kept) {
        List<GeneratedQuiz> generated = new ArrayList<>();
        List<FilterVerdict> verdicts = new ArrayList<>();
        for (int q = 1; q <= kept; q++) {
            generated.add(new GeneratedQuiz("질문 " + index + "-" + q, "가", List.of("가", "나", "다", "라"), 1, false));
            verdicts.add(new FilterVerdict(q, true, "ok", 90));
        }
        return new ChunkOutcome(index, status, status == ChunkStatus.FAILED ? "generate" : null,
                status == ChunkStatus.FAILED ? "boom" : null, "제목 " + index, "목표",
                List.of(new Concept(1, "개념 " + index, "정의")), generated, 0, verdicts, List.of(), 1L, type, reason);
    }

    private static ChunkOutcome vocabOutcome(int index, int from, int count) {
        List<VocabEntry> entries = new ArrayList<>();
        for (int i = from; i < from + count; i++) {
            entries.add(new VocabEntry("word" + i, "뜻" + i, "| word" + i + " | 뜻" + i + " |", List.of(), true));
        }
        return new ChunkOutcome(index, ChunkStatus.COMPLETED, null, null, "단어장 " + index, "", List.of(), List.of(),
                0, List.of(), List.of(), 1L, KnowledgeType.VOCAB, "단어표", entries);
    }

    private void stubOff(int index, ChunkOutcome outcome) {
        when(runner.run(eq(index), anyString(), anyList(), any(), any(), any(), anyInt(), any(), isNull()))
                .thenReturn(outcome);
    }

    private void stubOn(int index, ChunkOutcome outcome) {
        when(runner.run(eq(index), anyString(), anyList(), any(), any(), any(), anyInt(), any(), isNotNull()))
                .thenReturn(outcome);
    }

    private void stubBoth() {
        stubOff(1, outcome(1, ChunkStatus.COMPLETED, null, null, 1));
        stubOff(2, outcome(2, ChunkStatus.COMPLETED, null, null, 1));
        stubOn(1, outcome(1, ChunkStatus.COMPLETED, KnowledgeType.FACT, "용어 정의", 2));
        stubOn(2, outcome(2, ChunkStatus.COMPLETED, KnowledgeType.PROCESS,
                RouteStage.FALLBACK_REASON_PREFIX + "(timeout) — PROCESS 로 진행", 1));
    }

    private TrackCompareRun startAndGet(boolean noCache) {
        TrackCompareRun started = service.start(MEMBER, new StartTrackCompare("md-1", "라벨", noCache));
        return service.get(MEMBER, started.runId());
    }

    @Nested
    class 비교_실행 {

        @Test
        void 청크마다_off와_on을_둘_다_돌려_나란히_담는다() {
            stubBoth();

            TrackCompareRun run = startAndGet(false);

            assertThat(run.status()).isEqualTo(Status.COMPLETED);
            assertThat(run.fileName()).isEqualTo("노트.md");
            assertThat(run.chunks()).extracting(ChunkPair::index).containsExactly(1, 2);
            ChunkPair first = run.chunks().get(0);
            assertThat(first.text()).isEqualTo("청크 1");
            assertThat(first.pages()).containsExactly(1);
            assertThat(first.off().knowledgeType()).isNull();
            assertThat(first.on().knowledgeType()).isEqualTo(KnowledgeType.FACT);
            verify(runner, times(2)).run(anyInt(), anyString(), anyList(), any(), any(), any(), anyInt(), any(),
                    isNull());
            verify(runner, times(2)).run(anyInt(), anyString(), anyList(), any(), any(), any(), anyInt(), any(),
                    isNotNull());
        }

        @Test
        void 트랙_비교는_운영_기본값대로_개념_상한_없이_실행한다() {
            stubBoth();

            startAndGet(false);

            // off·on 모두 청크당 개념 상한 null
            verify(runner, times(4)).run(anyInt(), anyString(), anyList(), any(), any(), isNull(), anyInt(), any(),
                    any());
        }

        @Test
        void 요약에_트랙별_청크_수와_폴백_수와_off_on_문항_수를_담는다() {
            stubBoth();

            Summary summary = startAndGet(false).summary();

            assertThat(summary.trackCounts()).isEqualTo(Map.of(KnowledgeType.FACT, 1, KnowledgeType.PROCESS, 1));
            assertThat(summary.fallbackCount()).isEqualTo(1);
            assertThat(summary.offQuizzes()).isEqualTo(2);
            assertThat(summary.onQuizzes()).isEqualTo(3);
        }

        @Test
        void 트랙_비교_on_결과에_VOCAB_100개_선택이_반영된다() {
            // 단어장(DEV-658) — on 쪽 VOCAB 청크 항목을 파일 전체에서 100개로 골라 문항을 만든다. off 는 현행 그대로
            stubOff(1, outcome(1, ChunkStatus.COMPLETED, null, null, 0));
            stubOff(2, outcome(2, ChunkStatus.COMPLETED, null, null, 0));
            stubOn(1, vocabOutcome(1, 0, 300));
            stubOn(2, vocabOutcome(2, 300, 300));

            TrackCompareRun run = startAndGet(false);

            assertThat(run.summary().onQuizzes()).isEqualTo(100);
            assertThat(run.chunks()).allSatisfy(pair -> assertThat(pair.on().kept()).hasSize(50));
        }

        @Test
        void 한쪽_청크가_실패해도_다른_쪽과_다른_청크는_남는다() {
            stubOff(1, outcome(1, ChunkStatus.FAILED, null, null, 0));
            stubOff(2, outcome(2, ChunkStatus.COMPLETED, null, null, 1));
            stubOn(1, outcome(1, ChunkStatus.COMPLETED, KnowledgeType.RULE, "규정", 1));
            stubOn(2, outcome(2, ChunkStatus.COMPLETED, KnowledgeType.RULE, "규정", 1));

            TrackCompareRun run = startAndGet(false);

            assertThat(run.status()).isEqualTo(Status.COMPLETED);
            assertThat(run.chunks().get(0).off().status()).isEqualTo(ChunkStatus.FAILED);
            assertThat(run.chunks().get(0).on().status()).isEqualTo(ChunkStatus.COMPLETED);
            assertThat(run.chunks()).hasSize(2);
        }

        @Test
        void 전사가_실패하면_실행이_FAILED가_된다() {
            when(sourceText.read(any(), any(), any(), anyString())).thenThrow(new IllegalStateException("전사 실패"));

            TrackCompareRun run = startAndGet(false);

            assertThat(run.status()).isEqualTo(Status.FAILED);
            assertThat(run.error()).contains("전사 실패");
            assertThat(run.finishedAt()).isEqualTo(NOW);
        }

        @Test
        void 청크가_끝날_때마다_진행_상황이_갱신된다() {
            // given — 청크 2 를 돌릴 때 레지스트리에는 청크 1 짝이 이미 들어가 있어야 한다
            AtomicReference<List<Integer>> seenDuringSecond = new AtomicReference<>();
            stubOff(1, outcome(1, ChunkStatus.COMPLETED, null, null, 1));
            stubOn(1, outcome(1, ChunkStatus.COMPLETED, KnowledgeType.FACT, "R", 1));
            stubOn(2, outcome(2, ChunkStatus.COMPLETED, KnowledgeType.FACT, "R", 1));
            when(runner.run(eq(2), anyString(), anyList(), any(), any(), any(), anyInt(), any(), isNull()))
                    .thenAnswer(inv -> {
                        TrackCompareRun current = registry.all().get(0);
                        seenDuringSecond.set(current.chunks().stream().map(ChunkPair::index).toList());
                        assertThat(current.chunkCount()).isEqualTo(2);
                        return outcome(2, ChunkStatus.COMPLETED, null, null, 1);
                    });

            // when
            startAndGet(false);

            // then
            assertThat(seenDuringSecond.get()).containsExactly(1);
        }
    }

    @Nested
    class 캐시 {

        @Test
        void 캐시가_있으면_전사와_청킹을_다시_하지_않는다() {
            stubBoth();
            TrackCompareRun first = startAndGet(false);

            TrackCompareRun second = startAndGet(false);

            assertThat(first.cacheHit()).isFalse();
            assertThat(second.cacheHit()).isTrue();
            assertThat(second.chunks()).extracting(ChunkPair::text).containsExactly("청크 1", "청크 2");
            assertThat(second.chunks().get(1).pages()).containsExactly(2);
            verify(sourceText, times(1)).read(any(), any(), any(), anyString());
            verify(chunker, times(1)).chunk(anyList(), any());
        }

        @Test
        void noCache면_캐시를_무시하고_다시_저장한다() {
            stubBoth();
            startAndGet(false);

            TrackCompareRun second = startAndGet(true);
            TrackCompareRun third = startAndGet(false);

            assertThat(second.cacheHit()).isFalse();
            assertThat(third.cacheHit()).isTrue();
            verify(sourceText, times(2)).read(any(), any(), any(), anyString());
        }
    }
}
