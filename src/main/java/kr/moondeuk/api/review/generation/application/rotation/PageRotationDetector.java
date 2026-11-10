package kr.moondeuk.api.review.generation.application.rotation;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.core.task.TaskExecutor;
import org.springframework.stereotype.Component;

import io.micrometer.core.instrument.MeterRegistry;
import kr.moondeuk.api.review.generation.infrastructure.ai.DecisionClient;
import kr.moondeuk.api.review.generation.infrastructure.ai.DecisionClient.Choice;
import kr.moondeuk.api.review.generation.infrastructure.ai.DecisionClient.ChoiceDecision;
import kr.moondeuk.api.review.generation.infrastructure.ai.DecisionClient.ChoiceQuestion;
import kr.moondeuk.api.review.generation.infrastructure.ai.DecisionClient.ImagePart;
import kr.moondeuk.api.review.generation.infrastructure.ai.DecisionClient.InputPart;
import kr.moondeuk.api.review.generation.infrastructure.ai.DecisionClient.TextPart;
import kr.moondeuk.api.review.generation.infrastructure.ai.LlmConcurrencyLimiter;
import kr.moondeuk.api.review.generation.infrastructure.ai.splitter.pdf.PageImageRenderer;
import kr.moondeuk.api.review.generation.infrastructure.ai.splitter.pdf.PageImageRenderer.PageImage;
import lombok.extern.slf4j.Slf4j;

// 쪽 회전 판정(DEV-629) — 쪽마다 OpenAI Decisions API 를 1회 불러 몇 도 돌려야 바로 서는지 정한다. 실제 회전은 PdfPageRotator 몫.
// 방식은 4방향 비교: 같은 쪽을 시계 0·90·180·270 으로 돌린 이미지 4장(A~D)을 주고 바로 선 칸을 고르게 한다. 고른 칸의 회전각이
// 보정각이다. 원본(0°) 칸은 page % 4 로 쪽마다 옮긴다 — 늘 A 에 두면 모델의 A 편향이 "정방향 유지"로 숨는다.
// 이미지 1장을 주고 각도를 묻는 방식은 90↔270 을 혼동해(워크벤치 첫 실측 9/12) 쓰지 않는다. 4방향 비교는 12/12, 정방향 28쪽 유지.
// 쪽 판정은 가상 스레드 실행기에서 병렬, 호출은 LLM 리미터 안. 호출 실패는 그 쪽만 error(원본 그대로)로 두고 예외를 던지지 않는다.
// 두 단계(screen, 운영 기본): ① 원본 1장으로 "바로 섰나"만 묻고 확률이 문턱 이상이면 정방향으로 끝낸다 ② 그 밖(누움·판단 불가·
// 확신 부족·호출 실패)만 위의 4방향 비교로 각도를 정한다. 운영에선 누운 쪽이 드물어(1,586쪽 중 10쪽) 대부분 ①에서 끝난다 —
// 117쪽 정방향 스캔 26.5s→14.5s·쪽당 입력 토큰 1,941→603(0.5 vCPU, 2026-11-05). 각도는 늘 4방향 비교로만 정한다.
@Slf4j
@Component
@EnableConfigurationProperties(PdfRotationProperties.class)
public class PageRotationDetector {

    static final String QUESTION_NAME = "rotation";
    static final String UNREADABLE = "unreadable";
    static final List<String> LABELS = List.of("A", "B", "C", "D");
    static final String METRIC_PAGES = "pdf.rotation.pages";
    static final String METRIC_DURATION = "pdf.rotation.duration";
    static final String METRIC_TOKENS = "pdf.rotation.input_tokens";

    public static final String DEFAULT_PROMPT = "Images A, B, C and D show the same page of a Korean student's study "
            + "material (printed handouts, handwritten notes, scans or phone photos), each rotated differently. "
            + "Exactly one is upright.";
    public static final String DEFAULT_INSTRUCTIONS = "Which image shows the page upright, with its text reading "
            + "normally left-to-right and top-to-bottom?";

    private static final List<Choice> CHOICES = List.of(
            new Choice("A", "Image A is upright"),
            new Choice("B", "Image B is upright"),
            new Choice("C", "Image C is upright"),
            new Choice("D", "Image D is upright"),
            new Choice(UNREADABLE, "No readable text, or none can be judged upright"));

    static final String UPRIGHT = "upright";
    static final String SCREEN_QUESTION_NAME = "upright";
    static final String METRIC_SCREEN = "pdf.rotation.screen";
    public static final String SCREEN_PROMPT = "The image shows a page of a Korean student's study material (printed "
            + "handouts, handwritten notes, scans or phone photos).";
    public static final String SCREEN_INSTRUCTIONS = "Is the page upright, with its text reading normally "
            + "left-to-right and top-to-bottom?";
    private static final ChoiceQuestion SCREEN_QUESTION = new ChoiceQuestion(SCREEN_QUESTION_NAME, SCREEN_INSTRUCTIONS,
            List.of(new Choice(UPRIGHT, "The page is upright"),
                    new Choice("rotated", "The page is rotated sideways or upside down"),
                    new Choice(UNREADABLE, "No readable text, or it cannot be judged")));

    // 판정 조건 — 운영은 설정값(defaultSettings), 워크벤치는 실행 단위로 모델·문턱·detail·문구를 바꾼다.
    // screen 이면 1장 정방향 확인을 먼저 하고 screenThreshold 이상 정방향이면 4방향 비교를 건너뛴다
    public record Settings(String modelId, double threshold, String detail, String prompt, String instructions,
                           boolean screen, double screenThreshold) {

        // 4방향 비교만(워크벤치)
        public Settings(String modelId, double threshold, String detail, String prompt, String instructions) {
            this(modelId, threshold, detail, prompt, instructions, false, 1.0);
        }
    }

    private final DecisionClient decisionClient;
    private final LlmConcurrencyLimiter limiter;
    private final TaskExecutor executor;
    private final PdfRotationProperties properties;
    private final MeterRegistry meterRegistry;
    private final boolean screenEnabled;
    private final double screenThreshold;

    @Autowired
    public PageRotationDetector(DecisionClient decisionClient, LlmConcurrencyLimiter limiter,
                                @Qualifier("virtualTaskExecutor") TaskExecutor executor,
                                PdfRotationProperties properties, MeterRegistry meterRegistry,
                                @Value("${app.review.generation.pdf.rotation.screen.enabled}") boolean screenEnabled,
                                @Value("${app.review.generation.pdf.rotation.screen.threshold}") double screenThreshold) {
        if (screenThreshold < 0 || screenThreshold > 1) {
            throw new IllegalArgumentException("pdf.rotation.screen.threshold 는 0~1: " + screenThreshold);
        }
        this.decisionClient = decisionClient;
        this.limiter = limiter;
        this.executor = executor;
        this.properties = properties;
        this.meterRegistry = meterRegistry;
        this.screenEnabled = screenEnabled;
        this.screenThreshold = screenThreshold;
    }

    // 1장 확인 없이 4방향 비교만 — 테스트 조립용
    public PageRotationDetector(DecisionClient decisionClient, LlmConcurrencyLimiter limiter, TaskExecutor executor,
                                PdfRotationProperties properties, MeterRegistry meterRegistry) {
        this(decisionClient, limiter, executor, properties, meterRegistry, false, 1.0);
    }

    public PdfRotationProperties properties() {
        return properties;
    }

    public Settings defaultSettings() {
        return new Settings(properties.modelId(), properties.threshold(), properties.detail(), DEFAULT_PROMPT,
                DEFAULT_INSTRUCTIONS, screenEnabled, screenThreshold);
    }

    public List<PageRotation> detect(String contentId, List<PageImage> pages) {
        return detect(contentId, pages, defaultSettings());
    }

    // 이미 렌더한 쪽들을 한꺼번에 판정(워크벤치) — submit 후 await 와 같다
    public List<PageRotation> detect(String contentId, List<PageImage> pages, Settings settings) {
        long start = System.nanoTime();
        List<CompletableFuture<PageRotation>> futures = pages.stream().map(page -> submit(page, settings)).toList();
        return await(contentId, futures, start);
    }

    // 쪽 하나의 판정을 비동기로 출발시킨다 — 렌더하면서 쪽마다 불러 렌더와 판정을 겹친다(PdfSlicingService).
    // 호출 실패도 예외 대신 error 결과로 끝난다
    public CompletableFuture<PageRotation> submit(PageImage page, Settings settings) {
        return CompletableFuture.supplyAsync(() -> detectPage(page, settings), executor);
    }

    // 출발시킨 판정을 모두 기다려 쪽 순서로 돌려준다. startNanos 는 렌더 시작 시각(파일당 소요 계측 기준).
    // 계측: 쪽 결과별 카운터·파일당 소요·입력 토큰, 파일 요약 로그 1줄
    public List<PageRotation> await(String contentId, List<CompletableFuture<PageRotation>> futures,
                                    long startNanos) {
        List<PageRotation> results = new ArrayList<>(futures.stream().map(CompletableFuture::join).toList());
        results.sort(Comparator.comparingInt(PageRotation::page));
        long elapsedNanos = System.nanoTime() - startNanos;
        record(results, elapsedNanos);
        Map<Integer, Integer> rotated = rotatedPages(results);
        // screened = 1장 확인만으로 정방향이 확정된 쪽 수(나머지는 4방향 비교까지 갔다)
        log.info("쪽 회전 판정 [content={}, pages={}, screened={}, rotated={}, outcomes={}, inputTokens={}, ms={}]",
                contentId, results.size(), results.stream().filter(r -> UPRIGHT.equals(r.choice())).count(), rotated,
                outcomes(results),
                results.stream().mapToLong(PageRotation::inputTokens).sum(), elapsedNanos / 1_000_000);
        return results;
    }

    // 실제로 돌릴 쪽 → 시계 보정각
    public static Map<Integer, Integer> rotatedPages(List<PageRotation> rotations) {
        Map<Integer, Integer> angles = new LinkedHashMap<>();
        rotations.stream().filter(PageRotation::applied).forEach(r -> angles.put(r.page(), r.angle()));
        return angles;
    }

    // 칸 j 에 들어갈 원본 회전각 — 원본(0°)은 originCell 칸, 그 뒤 칸마다 +90
    public static List<Integer> cellRotations(int originCell) {
        return IntStream.range(0, LABELS.size()).mapToObj(j -> Math.floorMod(90 * (j - originCell), 360)).toList();
    }

    // ① 1장 정방향 확인(설정 시) → 확신 있는 정방향이면 끝, 아니면 ② 4방향 비교. 두 단계 토큰·소요는 합산한다
    private PageRotation detectPage(PageImage page, Settings settings) {
        if (!settings.screen()) {
            return compareRotations(page, settings);
        }
        long screenTokens = 0;
        long screenMs = 0;
        try {
            List<InputPart> input = List.of(new TextPart(SCREEN_PROMPT),
                    new ImagePart(PageImageRenderer.MIME_TYPE, page.jpeg()));
            ChoiceDecision screened = limiter.run(
                    () -> decisionClient.choose(settings.modelId(), input, settings.detail(), SCREEN_QUESTION));
            double probability = screened.choice() == null ? 0 : screened.probabilityOf(screened.choice());
            if (UPRIGHT.equals(screened.choice()) && probability >= settings.screenThreshold()) {
                meterRegistry.counter(METRIC_SCREEN, "result", "upright").increment();
                return new PageRotation(page.page(), UPRIGHT, 0, probability, screened.confidence(),
                        screened.probabilities(), false, screened.refusal(), null, screened.inputTokens(),
                        screened.durationMs());
            }
            screenTokens = screened.inputTokens();
            screenMs = screened.durationMs();
            meterRegistry.counter(METRIC_SCREEN, "result", "escalated").increment();
        } catch (RuntimeException e) {
            meterRegistry.counter(METRIC_SCREEN, "result", "error").increment();
            log.warn("쪽 회전 1단계 확인 실패, 4방향 비교로 [page={}]: {}", page.page(), e.toString());
        }
        PageRotation compared = compareRotations(page, settings);
        return new PageRotation(compared.page(), compared.choice(), compared.angle(), compared.probability(),
                compared.confidence(), compared.probabilities(), compared.applied(), compared.refusal(),
                compared.error(), compared.inputTokens() + screenTokens, compared.durationMs() + screenMs);
    }

    // 4방향 비교 — 같은 쪽을 0·90·180·270 으로 돌린 4장 중 바로 선 칸을 고른다
    private PageRotation compareRotations(PageImage page, Settings settings) {
        List<Integer> cells = cellRotations(Math.floorMod(page.page(), LABELS.size()));
        try {
            Map<Integer, byte[]> rotations = PageImageRenderer.rotations(page.jpeg());
            List<InputPart> input = new ArrayList<>();
            input.add(new TextPart(settings.prompt()));
            for (int cell = 0; cell < cells.size(); cell++) {
                input.add(new TextPart("Image " + LABELS.get(cell) + ":"));
                input.add(new ImagePart(PageImageRenderer.MIME_TYPE, rotations.get(cells.get(cell))));
            }
            ChoiceQuestion question = new ChoiceQuestion(QUESTION_NAME, settings.instructions(), CHOICES);
            ChoiceDecision decision = limiter.run(
                    () -> decisionClient.choose(settings.modelId(), input, settings.detail(), question));
            int cell = decision.choice() == null ? -1 : LABELS.indexOf(decision.choice());
            Integer angle = cell < 0 ? null : cells.get(cell);
            double probability = decision.choice() == null ? 0 : decision.probabilityOf(decision.choice());
            boolean applied = angle != null && angle != 0 && probability >= settings.threshold();
            return new PageRotation(page.page(), decision.choice(), angle, probability, decision.confidence(),
                    decision.probabilities(), applied, decision.refusal(), null, decision.inputTokens(),
                    decision.durationMs());
        } catch (RuntimeException e) {
            log.warn("쪽 회전 판정 실패, 원본 그대로 [page={}]: {}", page.page(), e.toString());
            return PageRotation.failed(page.page(),
                    e.getClass().getSimpleName() + (e.getMessage() == null ? "" : ": " + e.getMessage()));
        }
    }

    private void record(List<PageRotation> results, long elapsedNanos) {
        results.forEach(r -> meterRegistry.counter(METRIC_PAGES, "outcome", r.outcome()).increment());
        meterRegistry.timer(METRIC_DURATION).record(elapsedNanos, TimeUnit.NANOSECONDS);
        meterRegistry.summary(METRIC_TOKENS).record(results.stream().mapToLong(PageRotation::inputTokens).sum());
    }

    private static Map<String, Long> outcomes(List<PageRotation> results) {
        Map<String, Long> counts = new LinkedHashMap<>();
        results.forEach(r -> counts.merge(r.outcome(), 1L, Long::sum));
        return counts;
    }
}
