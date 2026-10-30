package kr.moondeuk.api.review.workbench.application.staged;

import java.time.Clock;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.task.TaskExecutor;
import org.springframework.stereotype.Service;

import kr.moondeuk.api.content.domain.Content;
import kr.moondeuk.api.content.repository.ContentRepository;
import kr.moondeuk.api.review.generation.application.GenerationModels;
import kr.moondeuk.api.review.generation.application.sentence.SentenceChunker;
import kr.moondeuk.api.review.generation.application.sentence.SentenceChunking;
import kr.moondeuk.api.review.generation.application.sentence.SentenceChunking.SentenceChunk;
import kr.moondeuk.api.review.generation.application.staged.StagedChunkRunner;
import kr.moondeuk.api.review.generation.application.staged.StagedModels;
import kr.moondeuk.api.review.generation.application.staged.StagedOptions;
import kr.moondeuk.api.review.generation.application.staged.StagedPromptDefaults;
import kr.moondeuk.api.review.generation.application.staged.StagedPrompts;
import kr.moondeuk.api.review.generation.application.staged.StagedSourceText;
import kr.moondeuk.api.review.generation.application.staged.TrackPromptDefaults;
import kr.moondeuk.api.review.generation.application.staged.TrackRouting;
import kr.moondeuk.api.review.generation.domain.sentence.FragmentSplitter.Fragment;
import kr.moondeuk.api.review.generation.domain.staged.ChunkOutcome;
import kr.moondeuk.api.review.generation.domain.staged.VocabQuizAssembler;
import kr.moondeuk.api.review.generation.exception.ContentAccessDeniedException;
import kr.moondeuk.api.review.generation.exception.ContentNotFoundException;
import kr.moondeuk.api.review.generation.infrastructure.ai.splitter.chunk.Chunk;
import kr.moondeuk.api.review.workbench.application.WorkbenchTraceContext;
import kr.moondeuk.api.review.workbench.domain.staged.TrackCompareRun;
import kr.moondeuk.api.review.workbench.domain.staged.TrackCompareRun.ChunkPair;
import kr.moondeuk.api.review.workbench.exception.WorkbenchRunAccessDeniedException;
import kr.moondeuk.api.review.workbench.exception.WorkbenchRunNotFoundException;
import kr.moondeuk.api.review.workbench.infrastructure.TrackCompareChunkCache;
import kr.moondeuk.api.review.workbench.infrastructure.TrackCompareChunkCache.CachedChunk;
import kr.moondeuk.api.review.workbench.infrastructure.TrackCompareChunkCache.CachedChunks;
import kr.moondeuk.api.review.workbench.infrastructure.TrackCompareRunFileStore;
import lombok.extern.slf4j.Slf4j;

// 워크벤치 트랙 비교(DEV-630) — 파일 하나를 운영 단계 기본값(옵션·서버 프롬프트·운영 모델)으로 전사·청킹하고, 청크마다 같은 청크를
// 라우터 off(현행 프롬프트)·on(트랙 프롬프트)으로 두 번 돌려 나란히 담는다. 분류가 맞는지와 트랙 때문에 개념·문항이 달라지는지를
// 한 화면에서 보려는 실험이라 청크당 개념·생성·필터 비용이 약 2배다. 전사·청킹은 TrackCompareChunkCache 로 재사용(noCache 면 무시하고 갱신).
// 검증(소유권)은 요청 스레드, 오케스트레이션은 virtualTaskExecutor. 청크 한쪽 실패는 그 결과만 FAILED(러너가 격리), 전사·청킹 실패만 실행 FAILED.
@Slf4j
@Service
public class TrackCompareService {

    static final int LIST_LIMIT = 50;
    private static final Pattern PAGE_NUMBER = Pattern.compile("(\\d+)");

    public record StartTrackCompare(String fileId, String label, boolean noCache) {
    }

    private final ContentRepository contentRepository;
    private final StagedSourceText sourceText;
    private final SentenceChunker sentenceChunker;
    private final StagedChunkRunner chunkRunner;
    private final StagedPrompts prompts;
    private final TrackRouting routing;
    private final TrackCompareChunkCache cache;
    private final TrackCompareRegistry registry;
    private final TrackCompareRunFileStore fileStore;
    private final StagedModels models;
    private final TaskExecutor executor;
    private final Clock clock;

    public TrackCompareService(ContentRepository contentRepository,
                               StagedSourceText sourceText,
                               SentenceChunker sentenceChunker,
                               StagedChunkRunner chunkRunner,
                               StagedPromptDefaults promptDefaults,
                               TrackPromptDefaults trackPromptDefaults,
                               TrackCompareChunkCache cache,
                               TrackCompareRegistry registry,
                               TrackCompareRunFileStore fileStore,
                               GenerationModels generationModels,
                               @Value("${app.review.generation.pdf.transcribe.model-id}") String transcribeModelId,
                               @Qualifier("virtualTaskExecutor") TaskExecutor executor,
                               Clock clock) {
        this.contentRepository = contentRepository;
        this.sourceText = sourceText;
        this.sentenceChunker = sentenceChunker;
        this.chunkRunner = chunkRunner;
        this.prompts = promptDefaults.defaults();
        this.routing = TrackRouting.from(trackPromptDefaults);
        this.cache = cache;
        this.registry = registry;
        this.fileStore = fileStore;
        // 운영 단계 경로(StagedQuizGenerator)와 같은 모델 — 전사는 운영 전사 모델, 나머지는 운영 생성 모델
        this.models = new StagedModels(null, null, null, null, null)
                .resolve(transcribeModelId, generationModels.generation());
        this.executor = executor;
        this.clock = clock;
    }

    public TrackCompareRun start(String memberId, StartTrackCompare command) {
        String fileId = command.fileId();
        if (fileId == null || fileId.isBlank()) {
            throw new IllegalArgumentException("fileId 는 필수입니다");
        }
        Content content = contentRepository.findById(fileId).orElseThrow(() -> new ContentNotFoundException(fileId));
        if (!content.isOwnedBy(memberId)) {
            throw new ContentAccessDeniedException();
        }
        TrackCompareRun run = TrackCompareRun.start(UUID.randomUUID().toString(), memberId, fileId,
                content.getName(), command.label(), clock.instant());
        registry.put(run);
        log.info("트랙 비교 시작 [runId={}, file={}, noCache={}]", run.runId(), fileId, command.noCache());
        executor.execute(() -> orchestrate(run.runId(), content, command.noCache()));
        return run;
    }

    // 메모리에 없으면 파일에서 되살린다(재기동 후 조회). 소유 검사는 되살린 뒤 — 남의 실행은 403
    public TrackCompareRun get(String memberId, String runId) {
        TrackCompareRun run = registry.find(runId)
                .or(() -> fileStore.load(runId).map(loaded -> {
                    registry.put(loaded);
                    return loaded;
                }))
                .orElseThrow(() -> new WorkbenchRunNotFoundException(runId));
        if (!run.isOwnedBy(memberId)) {
            throw new WorkbenchRunAccessDeniedException();
        }
        return run;
    }

    // 진행 중(메모리)과 지난 실행(파일)을 합쳐 최신순 — 같은 runId 는 메모리 쪽이 최신
    public List<TrackCompareRun> list(String memberId) {
        Map<String, TrackCompareRun> byId = new LinkedHashMap<>();
        for (TrackCompareRun run : fileStore.list(memberId, LIST_LIMIT)) {
            byId.put(run.runId(), run);
        }
        for (TrackCompareRun run : registry.all()) {
            if (run.isOwnedBy(memberId)) {
                byId.put(run.runId(), run);
            }
        }
        return byId.values().stream()
                .sorted(Comparator.comparing(TrackCompareRun::createdAt).reversed())
                .limit(LIST_LIMIT)
                .toList();
    }

    private void orchestrate(String runId, Content content, boolean noCache) {
        try {
            StagedOptions options = StagedOptions.defaults();
            String key = TrackCompareChunkCache.keyOf(models.transcribe(), options, prompts);
            Optional<CachedChunks> cached = noCache ? Optional.empty() : cache.load(content.getId(), key);
            CachedChunks chunks = cached.orElseGet(() -> chunkFresh(runId, content, options, key));
            registry.update(runId, run -> run.withChunking(cached.isPresent(), chunks.chunks().size()));

            List<CompletableFuture<Void>> futures = new ArrayList<>();
            for (CachedChunk chunk : chunks.chunks()) {
                CompletableFuture<ChunkOutcome> off = CompletableFuture.supplyAsync(
                        () -> traced(runId, "chunk-" + chunk.index() + "-off", () -> runChunk(chunk, options, null)),
                        executor);
                CompletableFuture<ChunkOutcome> on = CompletableFuture.supplyAsync(
                        () -> traced(runId, "chunk-" + chunk.index() + "-on", () -> runChunk(chunk, options, routing)),
                        executor);
                futures.add(off.thenCombine(on, (offOutcome, onOutcome) ->
                                new ChunkPair(chunk.index(), chunk.text(), pagesOf(chunk.sentences()), offOutcome,
                                        onOutcome))
                        .thenAccept(pair -> registry.update(runId, run -> run.withPair(pair))));
            }
            CompletableFuture.allOf(futures.toArray(new CompletableFuture[0])).join();
            // 단어장 청크(DEV-658) — 운영 경로처럼 on 쪽 단어 항목을 파일 전체에서 100개로 골라 문항을 채운다(off 는 현행 그대로)
            long seed = VocabQuizAssembler.seedOf(content.getId());
            registry.update(runId, run -> run.mapOn(on -> VocabQuizAssembler.apply(on, Set.of(), seed)));

            TrackCompareRun completed = registry.update(runId, run -> run.completed(clock.instant()));
            log.info("트랙 비교 완료 [runId={}, chunks={}, cacheHit={}, summary={}]", runId, completed.chunks().size(),
                    completed.cacheHit(), completed.summary());
            persist(completed);
        } catch (Exception e) {
            Throwable cause = e instanceof CompletionException && e.getCause() != null ? e.getCause() : e;
            log.error("트랙 비교 실패 [runId={}]", runId, cause);
            persist(registry.update(runId, run -> run.failed(describe(cause), clock.instant())));
        }
    }

    private CachedChunks chunkFresh(String runId, Content content, StagedOptions options, String key) {
        String text = traced(runId, "transcribe",
                () -> sourceText.read(content, options, prompts, models.transcribe()));
        if (text == null || text.isBlank()) {
            throw new IllegalStateException("원문이 비어 있습니다");
        }
        SentenceChunking chunking = sentenceChunker.chunk(List.of(Chunk.of(text)), options.chunk());
        List<CachedChunk> chunks = new ArrayList<>();
        for (SentenceChunk chunk : chunking.chunks()) {
            chunks.add(new CachedChunk(chunk.index(), chunk.text(),
                    chunking.sentences().subList(chunk.sentenceStart(), chunk.sentenceEnd())));
        }
        CachedChunks value = new CachedChunks(text, chunks);
        cache.save(content.getId(), key, value);
        return value;
    }

    private ChunkOutcome runChunk(CachedChunk chunk, StagedOptions options, TrackRouting routing) {
        return chunkRunner.run(chunk.index(), chunk.text(), chunk.sentences(), prompts, models,
                options.maxConceptsPerChunk(), options.quizzesPerConcept(), options.keepPerConcept(), routing);
    }

    // 문장 쪽 라벨(p3 등)의 첫 숫자 — 중복 없이 오름차순, 라벨이 없으면 빈 목록
    static List<Integer> pagesOf(List<Fragment> sentences) {
        TreeSet<Integer> pages = new TreeSet<>();
        for (Fragment sentence : sentences) {
            if (sentence.pageLabel() == null) {
                continue;
            }
            Matcher matcher = PAGE_NUMBER.matcher(sentence.pageLabel());
            if (matcher.find()) {
                pages.add(Integer.parseInt(matcher.group(1)));
            }
        }
        return List.copyOf(pages);
    }

    private static <T> T traced(String runId, String key, Supplier<T> call) {
        WorkbenchTraceContext.enter(runId, key);
        try {
            return call.get();
        } finally {
            WorkbenchTraceContext.exit();
        }
    }

    // 파일 저장 실패는 결과를 잃게 하지 않는다 — 메모리 결과는 GET 으로 여전히 조회된다
    private void persist(TrackCompareRun run) {
        try {
            fileStore.save(run);
        } catch (Exception e) {
            log.error("트랙 비교 실행 파일 저장 실패 [runId={}]", run.runId(), e);
        }
    }

    private static String describe(Throwable e) {
        return e.getClass().getSimpleName() + (e.getMessage() == null ? "" : ": " + e.getMessage());
    }
}
