package kr.moondeuk.api.review.workbench.application.rotation;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.Clock;
import java.util.ArrayList;
import java.util.Base64;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.encryption.InvalidPasswordException;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.task.TaskExecutor;
import org.springframework.stereotype.Service;

import kr.moondeuk.api.content.domain.Content;
import kr.moondeuk.api.content.domain.FileType;
import kr.moondeuk.api.content.repository.ContentRepository;
import kr.moondeuk.api.review.generation.application.FileFanoutLimiter;
import kr.moondeuk.api.review.generation.exception.ContentAccessDeniedException;
import kr.moondeuk.api.review.generation.exception.ContentNotFoundException;
import kr.moondeuk.api.review.generation.infrastructure.S3.S3ContentReader;
import kr.moondeuk.api.review.generation.infrastructure.ai.DecisionClient;
import kr.moondeuk.api.review.generation.infrastructure.ai.DecisionClient.ChoiceDecision;
import kr.moondeuk.api.review.generation.infrastructure.ai.LlmConcurrencyLimiter;
import kr.moondeuk.api.review.workbench.domain.rotation.RotationMethod;
import kr.moondeuk.api.review.workbench.domain.rotation.RotationOptions;
import kr.moondeuk.api.review.workbench.domain.rotation.RotationOptions.RotationMode;
import kr.moondeuk.api.review.workbench.domain.rotation.RotationPrompts;
import kr.moondeuk.api.review.workbench.domain.rotation.RotationRun;
import kr.moondeuk.api.review.workbench.domain.rotation.RotationRun.PageCorrection;
import kr.moondeuk.api.review.workbench.domain.rotation.RotationRun.PageInfo;
import kr.moondeuk.api.review.workbench.domain.rotation.RotationRun.Probability;
import kr.moondeuk.api.review.workbench.domain.rotation.RotationRun.Settings;
import kr.moondeuk.api.review.workbench.domain.rotation.RotationRun.Trial;
import kr.moondeuk.api.review.workbench.exception.WorkbenchRunAccessDeniedException;
import kr.moondeuk.api.review.workbench.exception.WorkbenchRunNotFoundException;
import kr.moondeuk.api.review.workbench.infrastructure.RotationRunFileStore;
import kr.moondeuk.api.review.generation.application.rotation.PageRotation;
import kr.moondeuk.api.review.generation.application.rotation.PageRotationDetector;
import kr.moondeuk.api.review.generation.exception.PdfParseException;
import kr.moondeuk.api.review.generation.infrastructure.ai.splitter.pdf.PageImageRenderer;
import kr.moondeuk.api.review.generation.infrastructure.ai.splitter.pdf.PageImageRenderer.PageImage;
import kr.moondeuk.api.review.generation.infrastructure.ai.splitter.pdf.PdfPageRotator;
import lombok.extern.slf4j.Slf4j;

// 회전 판정 워크벤치 — PDF 쪽을 렌더해 Decisions API(choice)로 방향을 판정한다. 전사·생성은 하지 않는다(회전 결과만).
//  - EVALUATE: 시계 0·90·180·270 으로 돌린 시험을 만들어 정답률·확률·혼동표를 잰다
//  - CORRECT: 운영 판정기(PageRotationDetector, DEV-629)를 그대로 불러 고른 칸 확률이 문턱 이상인 쪽만 /Rotate 를 고친
//    보정 PDF 를 남긴다 — 운영과 판정 결과가 같아야 워크벤치 검증이 의미가 있다
// 렌더한 쪽 이미지(원본 방향)와 보정 PDF 는 파일 저장소에 따로 둬 화면이 전후 비교에 쓴다. 검증(404/403/400)은 요청 스레드에서, 렌더·판정은 가상 스레드
// 실행기에서. 렌더(다운로드·PDFBox)는 파일 팬아웃 리미터 안, 판정 호출은 LLM 리미터 안에서 병렬로 돈다.
// 시험 하나의 실패(4xx·타임아웃)는 그 시험의 error 로 격리하고, 렌더 실패만 run FAILED. 완료·실패 시 파일로 남긴다.
@Slf4j
@Service
public class RotationRunService {

    // ppt·pptx 는 업로드 시 렌더링 PDF 로 저장되므로 PDF 와 같은 갈래(앱 사진 업로드도 images.pdf)
    private static final Set<FileType> SUPPORTED = EnumSet.of(FileType.PDF, FileType.PPT, FileType.PPTX);
    static final int PREVIEW_LONG_EDGE_PX = 240;
    static final String CORRECTED_PDF = "corrected.pdf";

    public record StartRotationRun(String fileId, String label, RotationOptions options, String model,
                                   RotationPrompts prompts) {
    }

    private final ContentRepository contentRepository;
    private final S3ContentReader contentReader;
    private final FileFanoutLimiter fanoutLimiter;
    private final PageImageRenderer renderer;
    private final PdfPageRotator rotator;
    private final PageRotationDetector detector;
    private final DecisionClient decisionClient;
    private final LlmConcurrencyLimiter llmLimiter;
    private final RotationRunRegistry registry;
    private final RotationRunFileStore fileStore;
    private final TaskExecutor executor;
    private final Clock clock;
    private final String defaultModel;

    // 파라미터 이름 s3ContentReader 가 프리사인 불요 private reader 빈을 고른다(PdfSlicingService 와 같음)
    public RotationRunService(ContentRepository contentRepository,
                              S3ContentReader s3ContentReader,
                              FileFanoutLimiter fanoutLimiter,
                              PageImageRenderer renderer,
                              PdfPageRotator rotator,
                              PageRotationDetector detector,
                              DecisionClient decisionClient,
                              LlmConcurrencyLimiter llmLimiter,
                              RotationRunRegistry registry,
                              RotationRunFileStore fileStore,
                              @Qualifier("virtualTaskExecutor") TaskExecutor executor,
                              Clock clock,
                              @Value("${app.workbench.rotation.default-model-id:openai:gpt-6-luna}") String defaultModel) {
        this.contentRepository = contentRepository;
        this.contentReader = s3ContentReader;
        this.fanoutLimiter = fanoutLimiter;
        this.renderer = renderer;
        this.rotator = rotator;
        this.detector = detector;
        this.decisionClient = decisionClient;
        this.llmLimiter = llmLimiter;
        this.registry = registry;
        this.fileStore = fileStore;
        this.executor = executor;
        this.clock = clock;
        this.defaultModel = defaultModel;
    }

    public RotationRun start(String memberId, StartRotationRun command) {
        String fileId = command.fileId();
        if (fileId == null || fileId.isBlank()) {
            throw new IllegalArgumentException("fileId 는 필수입니다");
        }
        Content content = contentRepository.findById(fileId).orElseThrow(() -> new ContentNotFoundException(fileId));
        if (!content.isOwnedBy(memberId)) {
            throw new ContentAccessDeniedException();
        }
        if (!SUPPORTED.contains(content.getFileType())) {
            throw new IllegalArgumentException("회전 판정은 pdf·ppt·pptx 만 지원합니다: " + content.getFileType());
        }
        RotationOptions options = command.options() == null ? RotationOptions.defaults() : command.options();
        String model = command.model() == null || command.model().isBlank() ? defaultModel : command.model().strip();
        RotationPrompts prompts = (command.prompts() == null ? new RotationPrompts(null, null, null, null)
                : command.prompts()).withDefaults(RotationPrompts.defaults());

        RotationRun run = RotationRun.start(UUID.randomUUID().toString(), memberId, fileId, command.label(),
                new Settings(options, model, prompts), clock.instant());
        registry.put(run);
        log.info("회전 판정 시작 [runId={}, mode={}, file={}, pages={}~{}, base={}, methods={}, threshold={}, model={}]",
                run.runId(), options.mode(), fileId, options.pageFrom(), options.pageTo(), options.baseRotation(),
                options.methods(), options.threshold(), model);
        executor.execute(() -> orchestrate(run.runId(), content));
        return run;
    }

    // 메모리에 없으면 파일에서 되살린다(재기동 후 조회). 소유 검사는 되살린 뒤 — 남의 실행은 403
    public RotationRun get(String memberId, String runId) {
        RotationRun run = registry.find(runId)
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

    public String defaultModel() {
        return defaultModel;
    }

    // 렌더한 쪽 이미지(원본 방향 JPEG) — 범위 밖 쪽이나 저장 전이면 404
    public byte[] pageImage(String memberId, String runId, int page) {
        get(memberId, runId);
        return fileStore.loadAsset(runId, pageImageName(page))
                .orElseThrow(() -> new WorkbenchRunNotFoundException(runId + " 의 " + page + "쪽 이미지"));
    }

    // 원본 PDF — 실행에 남은 fileId 로 S3 에서 다시 받는다(복사본을 두지 않는다)
    public byte[] originalPdf(String memberId, String runId) {
        RotationRun run = get(memberId, runId);
        Content content = contentRepository.findById(run.fileId())
                .orElseThrow(() -> new ContentNotFoundException(run.fileId()));
        return contentReader.download(content.getUrl());
    }

    public byte[] correctedPdf(String memberId, String runId) {
        get(memberId, runId);
        return fileStore.loadAsset(runId, CORRECTED_PDF)
                .orElseThrow(() -> new WorkbenchRunNotFoundException(runId + " 의 보정 PDF"));
    }

    private static String pageImageName(int page) {
        return "p" + page + ".jpg";
    }

    private void orchestrate(String runId, Content content) {
        Settings settings = registry.find(runId).orElseThrow().settings();
        RotationOptions options = settings.options();
        try {
            byte[] source = fanoutLimiter.run(() -> contentReader.download(content.getUrl()));
            Rendered rendered = fanoutLimiter.run(() -> render(source, options));
            for (PageImage page : rendered.pages()) {
                fileStore.saveAsset(runId, pageImageName(page.page()), page.jpeg());
            }
            List<PageInfo> pages = rendered.pages().stream().map(RotationRunService::toPageInfo).toList();
            registry.update(runId, run -> run.withPages(rendered.pageCount(), pages,
                    options.plannedTrials(pages.size())));

            if (options.mode() == RotationMode.CORRECT) {
                correctPages(runId, content, rendered.pages(), settings, source);
            } else {
                evaluate(runId, rendered.pages(), settings);
            }

            RotationRun completed = registry.update(runId, run -> run.completed(clock.instant()));
            log.info("회전 판정 완료 [runId={}, trials={}]", runId, completed.doneTrials());
            persist(completed);
        } catch (Exception e) {
            Throwable cause = e instanceof CompletionException && e.getCause() != null ? e.getCause() : e;
            log.error("회전 판정 실패 [runId={}]", runId, cause);
            RotationRun failed = registry.update(runId, run -> run.failed(describe(cause), clock.instant()));
            persist(failed);
        }
    }

    private record Rendered(int pageCount, List<PageImage> pages) {
    }

    private Rendered render(byte[] source, RotationOptions options) {
        try (PDDocument document = Loader.loadPDF(source)) {
            return new Rendered(document.getNumberOfPages(),
                    renderer.render(document, options.pageFrom(), options.pageTo(), options.longEdgePx()));
        } catch (InvalidPasswordException e) {
            throw new PdfParseException("비밀번호로 보호된 PDF는 지원하지 않습니다", e);
        } catch (IOException e) {
            throw new UncheckedIOException("PDF 를 열 수 없습니다", e);
        }
    }

    // 쪽마다 회전본 4장을 한 번만 만들어 그 쪽의 시험들이 같이 쓴다
    private void evaluate(String runId, List<PageImage> pages, Settings settings) {
        RotationOptions options = settings.options();
        List<CompletableFuture<Void>> futures = new ArrayList<>();
        for (PageImage page : pages) {
            Map<Integer, byte[]> rotations = PageImageRenderer.rotations(page.jpeg());
            for (RotationMethod method : options.methods()) {
                for (int variant = 0; variant < RotationMethod.VARIANTS; variant++) {
                    int v = variant;
                    futures.add(CompletableFuture.runAsync(() -> {
                        Trial trial = judge(page.page(), rotations, method, v, settings);
                        registry.update(runId, run -> run.withTrial(trial));
                    }, executor));
                }
            }
        }
        CompletableFuture.allOf(futures.toArray(new CompletableFuture[0])).join();
    }

    // 운영 판정기에 화면의 모델·문턱·detail·4방향 비교 문구를 넘긴다 → 적용된 쪽만 /Rotate 를 고친 보정 PDF 저장
    private void correctPages(String runId, Content content, List<PageImage> pages, Settings settings,
                              byte[] source) {
        RotationOptions options = settings.options();
        PageRotationDetector.Settings detectorSettings = new PageRotationDetector.Settings(settings.model(),
                options.threshold(), options.detail(), settings.prompts().comparePrompt(),
                settings.prompts().compareInstructions());
        List<PageRotation> rotations = detector.detect(content.getId(), pages, detectorSettings);
        Map<Integer, Integer> pdfRotateByPage = new LinkedHashMap<>();
        pages.forEach(p -> pdfRotateByPage.put(p.page(), p.pdfRotate()));
        for (PageRotation rotation : rotations) {
            PageCorrection correction = toCorrection(rotation, pdfRotateByPage.getOrDefault(rotation.page(), 0));
            registry.update(runId, run -> run.withCorrection(correction));
        }

        Map<Integer, Integer> angles = PageRotationDetector.rotatedPages(rotations);
        byte[] corrected = fanoutLimiter.run(() -> rotator.rotate(source, angles));
        fileStore.saveAsset(runId, CORRECTED_PDF, corrected);
        log.info("회전 보정 PDF 저장 [runId={}, rotated={}]", runId, angles);
    }

    private static PageCorrection toCorrection(PageRotation r, int pdfRotate) {
        List<Probability> probabilities = r.probabilities().stream()
                .map(p -> new Probability(p.value(), p.probability()))
                .toList();
        int applied = r.applied() ? r.angle() : 0;
        return new PageCorrection(r.page(), r.choice(), r.angle(), r.probability(), r.confidence(), probabilities,
                r.applied(), Math.floorMod(pdfRotate + applied, 360), r.refusal(), r.error(), r.inputTokens(),
                r.durationMs());
    }

    // 시험 하나 — 호출 실패는 error 로 남기고 다른 시험은 계속한다
    private Trial judge(int page, Map<Integer, byte[]> rotations, RotationMethod method, int variant,
                        Settings settings) {
        int base = settings.options().baseRotation();
        Integer applied = method == RotationMethod.ABSOLUTE ? RotationMethod.appliedRotation(variant) : null;
        List<Integer> cells = method == RotationMethod.COMPARE ? RotationMethod.cellRotations(base, variant) : List.of();
        String expected = method == RotationMethod.ABSOLUTE
                ? RotationMethod.absoluteExpected(base, applied)
                : RotationMethod.compareExpected(variant);
        try {
            ChoiceDecision decision = llmLimiter.run(() -> decisionClient.choose(settings.model(),
                    RotationQuestions.input(method, settings.prompts(), rotations, applied, cells,
                            PageImageRenderer.MIME_TYPE),
                    settings.options().detail(),
                    RotationQuestions.question(method, settings.prompts())));
            List<Probability> probabilities = decision.probabilities().stream()
                    .map(p -> new Probability(p.value(), p.probability()))
                    .toList();
            return new Trial(method, page, variant, applied, cells, expected, decision.choice(),
                    expected.equals(decision.choice()), probabilities, decision.confidence(), decision.refusal(), null,
                    decision.inputTokens(), decision.durationMs());
        } catch (RuntimeException e) {
            log.warn("회전 판정 시험 실패 [page={}, method={}, variant={}]: {}", page, method, variant, e.toString());
            return new Trial(method, page, variant, applied, cells, expected, null, false, List.of(), null, null,
                    describe(e), 0, 0);
        }
    }

    private static PageInfo toPageInfo(PageImage page) {
        String preview = "data:" + PageImageRenderer.MIME_TYPE + ";base64,"
                + Base64.getEncoder().encodeToString(PageImageRenderer.preview(page.jpeg(), PREVIEW_LONG_EDGE_PX));
        return new PageInfo(page.page(), page.pdfRotate(), page.width(), page.height(), preview);
    }

    // 파일 저장 실패는 결과를 잃게 하지 않는다 — 메모리 결과는 GET 으로 여전히 조회 가능하므로 persistError 만 남긴다
    private void persist(RotationRun run) {
        try {
            fileStore.save(run);
        } catch (Exception e) {
            log.error("회전 판정 실행 파일 저장 실패 [runId={}]", run.runId(), e);
            registry.update(run.runId(), r -> r.withPersistError(e.getMessage()));
        }
    }

    private static String describe(Throwable e) {
        return e.getClass().getSimpleName() + (e.getMessage() == null ? "" : ": " + e.getMessage());
    }
}
