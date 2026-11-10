package kr.moondeuk.api.review.generation.application;

import kr.moondeuk.api.review.reviewcard.application.ReviewCardService;

import kr.moondeuk.api.billing.application.GenerationBillingService;
import kr.moondeuk.api.content.domain.Content;
import kr.moondeuk.api.review.generation.application.cluster.ClusterFileQuizGenerator;
import kr.moondeuk.api.review.generation.application.staged.StagedProgress;
import kr.moondeuk.api.review.generation.application.staged.StagedQuizGenerator;
import kr.moondeuk.api.review.generation.exception.ContentNotFoundException;
import kr.moondeuk.api.review.generation.exception.InvalidQuizChoicesException;
import kr.moondeuk.api.content.repository.ContentRepository;
import kr.moondeuk.api.content.repository.NotionImageRepository;
import kr.moondeuk.api.review.generation.infrastructure.ai.QuizSourceDocument;
import kr.moondeuk.api.review.generation.infrastructure.ai.QuizSourceImage;
import kr.moondeuk.api.review.quiz.domain.Quiz;
import kr.moondeuk.api.review.quiz.domain.QuizCommand;
import kr.moondeuk.api.review.quiz.domain.QuizFolder;
import kr.moondeuk.api.review.quiz.domain.QuizFolderPurpose;
import kr.moondeuk.api.review.quiz.domain.QuizFolderSource;
import kr.moondeuk.api.review.quiz.domain.SourceType;
import kr.moondeuk.api.review.generation.domain.QuizGenerationFailureCode;
import kr.moondeuk.api.review.generation.domain.QuizGenerationJob;
import kr.moondeuk.api.review.generation.domain.QuizGenerationMode;
import kr.moondeuk.api.review.generation.domain.QuizGenerationSucceededEvent;
import kr.moondeuk.api.review.generation.domain.QuizGenerationStatus;
import kr.moondeuk.api.review.quiz.repository.QuizFolderRepository;
import kr.moondeuk.api.review.generation.domain.staged.StagedGeneration;
import kr.moondeuk.api.review.topic.domain.Concept;
import kr.moondeuk.api.review.topic.domain.ConceptRepository;
import kr.moondeuk.api.review.topic.domain.Topic;
import kr.moondeuk.api.review.topic.domain.TopicRepository;
import kr.moondeuk.api.review.generation.repository.QuizGenerationJobProgressRepository;
import kr.moondeuk.api.review.generation.repository.QuizGenerationJobRepository;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import kr.moondeuk.api.review.generation.infrastructure.ai.LlmConcurrencyLimiter;
import kr.moondeuk.api.review.generation.infrastructure.ai.LlmClient;
import kr.moondeuk.api.review.generation.infrastructure.ai.LlmFileTrace;
import kr.moondeuk.api.push.application.PushRescheduler;
import kr.moondeuk.api.shared.analytics.PostHogAnalytics;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.core.task.TaskExecutor;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.slf4j.MDC;

// 파일 여러 개 → 폴더 1개 파이프라인(DEV-248). 파일별로 독립 시도 — 부분 실패 정책.
// 단계별 잡 저장은 각각 짧은 트랜잭션 — 내부 LLM 장시간 호출이 있으므로 전체를 한 트랜잭션으로 묶지 않는다.
@Slf4j
@Service
public class QuizGenerationService {

    static final String MDC_JOB_ID = "jobId";
    // 치명 오류(Error) 실패 문구(DEV-623) — 메모리 부족은 따로 구분해 DB 에서 사유를 찾을 수 있게 한다
    // (OOM 직후엔 로그 송신 스레드가 죽어 로그가 끊길 수 있다)
    static final String OUT_OF_MEMORY_MESSAGE = "서버 메모리가 부족해 생성하지 못했습니다. 잠시 후 다시 시도해 주세요.";
    static final String FATAL_ERROR_MESSAGE = "서버 오류로 생성하지 못했습니다. 잠시 후 다시 시도해 주세요.";

    private final QuizGenerationJobRepository jobRepository;
    private final QuizFolderRepository folderRepository;
    private final TopicRepository topicRepository;
    private final ConceptRepository conceptRepository;
    private final ContentRepository contentRepository;
    private final NotionImageRepository notionImageRepository;
    private final LlmClient llmClient;
    private final GenerationModels models;
    // 생성 소요 관측(DEV-615 후속) — PostHog 이벤트와 별개로 그라파나에서 잡·파일 소요와 진행 중 잡 수를 본다.
    // 잡 타이머 버킷은 앱 폴링 한도(300초) 앞뒤로 둔다: 30s·60s·120s·180s·300s·600s·900s
    private final AtomicInteger activeJobs = new AtomicInteger();
    // 잡 타이머의 source 태그용 — 성공 파일 중 노션이 있던 잡 ID(기록 뒤 제거)
    private final java.util.Set<String> notionJobs = java.util.concurrent.ConcurrentHashMap.newKeySet();
    private final ReviewCardService reviewCardService;
    private final PostHogAnalytics analytics;
    private final GenerationBillingService generationBillingService;
    private final GenerationRouter router;
    private final ClusterFileQuizGenerator clusterGenerator;
    private final SlicedPdfQuizGenerator pdfGenerator;
    private final PdfTranscribeQuizGenerator pdfTranscribeGenerator;
    private final StagedQuizGenerator stagedGenerator;
    private final MeterRegistry meterRegistry;
    private final PushRescheduler pushRescheduler;
    private final TaskExecutor executor;
    private final LlmConcurrencyLimiter limiter;
    private final LlmFileTrace fileTrace;
    private final FolderTitleGenerator titleGenerator;
    // 진행률 전용 저장(DEV-655) — 마지막 저장값보다 progressSaveStep 이상 오를 때만 쓴다
    private final QuizGenerationJobProgressRepository progressRepository;
    private final ApplicationEventPublisher eventPublisher;
    private final int progressSaveStep;
    // 잡 결과 통지(리그 v3) — 리그 문제집 용도 판정·성공/실패 반영
    private final List<QuizGenerationHook> hooks;

    public QuizGenerationService(QuizGenerationJobRepository jobRepository,
                                 QuizFolderRepository folderRepository,
                                 TopicRepository topicRepository,
                                 ConceptRepository conceptRepository,
                                 ContentRepository contentRepository,
                                 NotionImageRepository notionImageRepository,
                                 LlmClient llmClient,
                                 ReviewCardService reviewCardService,
                                 PostHogAnalytics analytics,
                                 GenerationBillingService generationBillingService,
                                 GenerationRouter router,
                                 ClusterFileQuizGenerator clusterGenerator,
                                 SlicedPdfQuizGenerator pdfGenerator,
                                 PdfTranscribeQuizGenerator pdfTranscribeGenerator,
                                 StagedQuizGenerator stagedGenerator,
                                 MeterRegistry meterRegistry,
                                 PushRescheduler pushRescheduler,
                                 @Qualifier("virtualTaskExecutor") TaskExecutor executor,
                                 LlmConcurrencyLimiter limiter,
                                 LlmFileTrace fileTrace,
                                 FolderTitleGenerator titleGenerator,
                                 GenerationModels models,
                                 QuizGenerationJobProgressRepository progressRepository,
                                 ApplicationEventPublisher eventPublisher,
                                 @Value("${app.review.generation.progress.save-step}") int progressSaveStep,
                                 List<QuizGenerationHook> hooks) {
        this.jobRepository = jobRepository;
        this.eventPublisher = eventPublisher;
        this.folderRepository = folderRepository;
        this.topicRepository = topicRepository;
        this.conceptRepository = conceptRepository;
        this.contentRepository = contentRepository;
        this.notionImageRepository = notionImageRepository;
        this.llmClient = llmClient;
        this.reviewCardService = reviewCardService;
        this.analytics = analytics;
        this.generationBillingService = generationBillingService;
        this.router = router;
        this.clusterGenerator = clusterGenerator;
        this.pdfGenerator = pdfGenerator;
        this.pdfTranscribeGenerator = pdfTranscribeGenerator;
        this.stagedGenerator = stagedGenerator;
        this.meterRegistry = meterRegistry;
        this.pushRescheduler = pushRescheduler;
        this.executor = executor;
        this.limiter = limiter;
        this.fileTrace = fileTrace;
        this.titleGenerator = titleGenerator;
        this.models = models;
        this.progressRepository = progressRepository;
        this.progressSaveStep = progressSaveStep;
        this.hooks = List.copyOf(hooks);
        Gauge.builder("quiz.generation.jobs.active", activeJobs, AtomicInteger::get)
                .description("진행 중인 퀴즈 생성 잡 수").register(meterRegistry);
    }

    // 잡 실행 동안 MDC에 jobId를 심는다 — 로그의 구조화 필드이자 Sentry 이벤트 태그(SentryMdcContextProcessor)가 된다.
    // 비동기 스레드는 mdcTaskDecorator가 끝에서 MDC를 비우지만, 동기 호출(테스트 등)도 오염이 없도록 finally로 지운다.
    @Async
    public void generateAsync(String jobId) {
        MDC.put(MDC_JOB_ID, jobId);
        try {
            generate(jobId);
        } finally {
            MDC.remove(MDC_JOB_ID);
        }
    }

    private void generate(String jobId) {
        long startNanos = System.nanoTime();
        QuizGenerationJob job = jobRepository.findById(jobId).orElse(null);
        if (job == null) {
            log.warn("생성 대상 잡이 사라졌습니다: {}", jobId);
            return;
        }
        AtomicBoolean settled = new AtomicBoolean();
        activeJobs.incrementAndGet();
        try {
            generateJob(job, startNanos, settled);
        } catch (Throwable e) {
            // 파일 Future 밖에서 난 오류는 join 이 CompletionException 으로 감싼다 — 원인으로 사유를 정하고,
            // 정리 뒤 Error 는 벗겨서 던진다. @Async 미처리 예외 핸들러·Sentry 가 원래 Error 를 받는다(DEV-623)
            Throwable cause = e instanceof CompletionException && e.getCause() != null ? e.getCause() : e;
            settleIfUnsettled(job, settled, cause);
            if (cause instanceof Error error) {
                throw error;
            }
            throw e;
        } finally {
            activeJobs.decrementAndGet();
            recordJobDuration(job, startNanos);
        }
    }

    // 잡 소요 타이머 — 성공·실패 모두 기록한다. source 는 PostHog 와 같은 규칙(노션 파일이 하나라도 있으면 notion)
    private void recordJobDuration(QuizGenerationJob job, long startNanos) {
        String result = job.getStatus() == QuizGenerationStatus.SUCCEEDED ? "succeeded" : "failed";
        String source = notionJobs.remove(job.getId()) ? "notion" : job.getSource().analyticsValue();
        Timer.builder("quiz.generation.job")
                .description("퀴즈 생성 잡 소요(run→succeed/fail)")
                .tags("result", result, "source", source)
                .serviceLevelObjectives(Duration.ofSeconds(30), Duration.ofSeconds(60), Duration.ofSeconds(120),
                        Duration.ofSeconds(180), Duration.ofSeconds(300), Duration.ofSeconds(600), Duration.ofSeconds(900))
                .register(meterRegistry)
                .record(Duration.ofNanos(System.nanoTime() - startNanos));
    }

    // 잡 안전망(DEV-623) — 파일·폴더 경계 밖으로 무엇이 새도(OOM 등 Error 포함) 잡을 RUNNING·미환불로 남기지 않는다.
    // 예전엔 재기동 복구(SyncRecoveryRunner)까지 RUNNING 이었다(10/12 잡 32시간). 이미 정산한 잡은 건드리지 않아
    // 이중 환불이 없고, 정리 자체가 실패해도 원래 오류를 가리지 않는다(suppressed 로 붙인다).
    private void settleIfUnsettled(QuizGenerationJob job, AtomicBoolean settled, Throwable cause) {
        if (settled.get()) {
            return;
        }
        log.error("퀴즈 생성 잡 비정상 종료 — 실패로 정리하고 정산한다: {}", job.getId(), cause);
        try {
            boolean failedHere = false;
            synchronized (job) {
                if (job.getStatus() == QuizGenerationStatus.PENDING
                        || job.getStatus() == QuizGenerationStatus.RUNNING) {
                    job.fail(QuizGenerationFailureCode.from(cause), failureMessageOf(cause));
                    failedHere = true;
                }
                jobRepository.save(job);
            }
            if (failedHere) {
                recordFailure(job);
            }
            settle(job, refundOf(job), settled);
            // 안전망으로 끝난 잡도 확장점(리그 v3)에 알린다 — 사용자 리그가 준비 중으로 남지 않게
            notifyHooks(job);
        } catch (Throwable cleanup) {
            cause.addSuppressed(cleanup);
            log.error("퀴즈 생성 잡 실패 정리 실패: {}", job.getId(), cleanup);
        }
    }

    // 정산은 잡당 한 번 — 호출 전에 표시해 정산이 던져도 안전망이 다시 환불하지 않는다
    private void settle(QuizGenerationJob job, int refundCredits, AtomicBoolean settled) {
        settled.set(true);
        generationBillingService.settle(job.getMemberId(), job.getId(), refundCredits);
    }

    // 성공이면 실패 파일분만, 아니면 선차감 전량
    private static int refundOf(QuizGenerationJob job) {
        return job.getStatus() == QuizGenerationStatus.SUCCEEDED ? job.refundableCredits() : job.totalCredits();
    }

    // 실패 문구 — 사용자에게 표시된다. Error 는 원문("Java heap space") 대신 고정 문구(위 상수)로 남긴다(DEV-623)
    private static String failureMessageOf(Throwable e) {
        if (e instanceof OutOfMemoryError) {
            return OUT_OF_MEMORY_MESSAGE;
        }
        if (e instanceof Error) {
            return FATAL_ERROR_MESSAGE;
        }
        return e.getMessage() != null ? e.getMessage() : "퀴즈 생성에 실패했습니다.";
    }

    private void generateJob(QuizGenerationJob job, long startNanos, AtomicBoolean settled) {
        String jobId = job.getId();
        job.run();
        jobRepository.save(job);

        // 파일별로 독립 시도 — 하나가 실패해도 나머지는 계속 (부분 실패 정책).
        // 파일들은 가상 스레드로 동시에 처리한다 — 폴더 생성 시간이 파일 시간의 합이 아니라 가장 느린 파일 하나가 된다.
        // 동시 실행 상한은 따로 두지 않고 LLM 리프 호출의 LlmConcurrencyLimiter 하나로 묶는다(2026-09-30 결정).
        // 각 파일 결과는 끝나는 즉시 잡에 반영·저장돼 폴링하는 앱이 progress 를 실시간으로 본다.
        // join 은 파일 순서대로 — 어느 파일이 먼저 끝나든 폴더 문항 순서·소스 태깅은 순차 처리와 같다.
        // 진행률 마지막 저장값(DEV-655) — 전용 저장과 파일 종료 저장이 함께 갱신한다(job 잠금 안)
        AtomicInteger savedProgress = new AtomicInteger(job.getProgress());
        List<CompletableFuture<FileOutcome>> futures = job.getFiles().stream()
                .map(file -> CompletableFuture
                        .supplyAsync(() -> processFile(job, file, savedProgress), executor)
                        .thenApply(outcome -> {
                            applyOutcome(job, outcome, savedProgress);
                            return outcome;
                        }))
                .toList();
        List<FileOutcome> outcomes = futures.stream().map(CompletableFuture::join).toList();
        // 파일 경계에서 받은 Error(OOM 등) — 잡 정리·정산을 끝낸 뒤 다시 던진다(DEV-623)
        Error fatal = outcomes.stream()
                .map(FileOutcome::failure)
                .filter(Error.class::isInstance)
                .map(Error.class::cast)
                .findFirst().orElse(null);

        boolean anyNotion = false;
        List<QuizCommand> commands = new ArrayList<>();
        Map<String, Content> loadedContents = new HashMap<>();
        for (FileOutcome outcome : outcomes) {
            if (!outcome.succeeded()) {
                continue;
            }
            anyNotion |= outcome.content().isFromNotion();
            if (outcome.content().isFromNotion()) {
                notionJobs.add(job.getId());
            }
            commands.addAll(outcome.commands());
            loadedContents.put(outcome.content().getId(), outcome.content());
        }

        if (!job.hasAnySucceededFile()) {
            job.fail(job.overallFailureCode(), overallFailureMessage(job));
            jobRepository.save(job);
            recordFailure(job);
            settle(job, job.totalCredits(), settled);
            notifyHooks(job);
            throwIfFatal(fatal);
            return;
        }

        try {
            // 생성된 전 문항이 유효한 객관식 보기를 가져야 한다(정책) — 하나라도 불량이면 폴더 생성 실패로 처리(재시도).
            requireValidChoices(commands);
            // 폴더 소스 타입도 실제 유래를 따른다 — 예전엔 노션 유래도 FILE 로 저장했다(DEV-373).
            List<QuizFolderSource> sources = job.succeededFileIds().stream()
                    .map(fileId -> new QuizFolderSource(fileId,
                            sourceTypeOf(loadedContents.get(fileId))))
                    .toList();
            // 폴더 생성 직전에 AI 제목으로 교체한다(DEV-567) — 폴더는 이 아래에서 처음 생기므로 사용자
            // rename 과 경합이 없다. 사용자 지정 이름은 건드리지 않고, 제목 생성 실패는 기존 이름 폴백.
            // 적용 대상은 이미지 소스만(파일명이 무의미한 소스) — shouldAutoTitle 참조.
            if (job.shouldAutoTitle()) {
                job.applyGeneratedTitle(titleGenerator.generate(job.getFolderName(), commands));
            }
            QuizFolder folder = QuizFolder.create(job.getMemberId(), job.getFolderName(),
                    sources, commands).folder();
            // 리그 문제집(리그 v3)은 소유자에게도 숨기고 복습 카드를 만들지 않는다 — 리그가 취소되면 그때 초기화한다
            if (folderPurposeOf(jobId) == QuizFolderPurpose.LEAGUE) {
                folder.markAsLeagueFolder();
            }
            // 주제·개념을 폴더(퀴즈)보다 먼저 저장한다 — 퀴즈가 topic_id·concept_id 를 가리킨다. 폴더 저장이 실패하면
            // 읽히지 않는 고아 주제만 남지만, 반대 순서면 없는 주제를 가리키는 퀴즈가 남는다(DEV-627, 트랜잭션 없음은 기존과 같다)
            saveTopics(folder.getId(), outcomes);
            folderRepository.save(folder);
            if (!folder.isLeagueFolder()) {
                reviewCardService.initializeCards(
                        folder.getQuizzes().stream().map(Quiz::getId).toList(), Instant.now());
            }
            job.succeed(folder.getId());
            double durationSeconds = (System.nanoTime() - startNanos) / 1_000_000_000.0;
            // 노션은 서버가 콘텐츠로 판정하므로 우선. 아니면 클라이언트가 선언한 출처(file·image)를 그대로 계측한다(DEV-571).
            String sourceType = anyNotion ? "notion" : job.getSource().analyticsValue();
            analytics.quizGenerationCompleted(job.getMemberId(), folder.getQuizzes().size(),
                    durationSeconds, sourceType);
            // 새 카드는 즉시 due — 앱이 죽어 있어도 다음 발사 틱에 푸시로 잠금화면을 깨운다 (DEV-528)
            if (!folder.isLeagueFolder()) {
                pushRescheduler.scheduleImmediate(job.getMemberId());
            }
        } catch (Throwable e) {
            log.error("퀴즈 폴더 생성 실패: {}", jobId, e);
            job.fail(QuizGenerationFailureCode.from(e), failureMessageOf(e));
            recordFailure(job);
            if (fatal == null && e instanceof Error error) {
                fatal = error;
            }
        }
        jobRepository.save(job);
        // 완료 문구 푸시(DEV-634) — 성공이 저장된 뒤 한 번만 알린다
        // 푸시는 부가 기능이다 — 발행이 던져도 아래 정산을 건너뛰지 않게 삼킨다
        if (job.getStatus() == QuizGenerationStatus.SUCCEEDED) {
            try {
                eventPublisher.publishEvent(new QuizGenerationSucceededEvent(job.getId(), job.getMemberId(),
                        job.getFolderId(), job.getFolderName(), QuizGenerationMode.GENERATE));
            } catch (Exception e) {
                log.error("생성 완료 사건 발행 실패: jobId={}", job.getId(), e);
            }
        }
        // 정산 — 실패 파일분 크레딧을 차감된 버킷으로 환불한다. 잡 상태 저장 후 수행해
        // 정산 실패가 잡 결과를 깨지 않게 한다. 폴더 생성 실패(전체 실패)면 전량 환불.
        settle(job, refundOf(job), settled);
        notifyHooks(job);
        throwIfFatal(fatal);
    }

    private static void throwIfFatal(Error fatal) {
        if (fatal != null) {
            throw fatal;
        }
    }

    private QuizFolderPurpose folderPurposeOf(String jobId) {
        return hooks.stream().map(hook -> hook.folderPurpose(jobId))
                .filter(purpose -> purpose == QuizFolderPurpose.LEAGUE)
                .findFirst().orElse(QuizFolderPurpose.NORMAL);
    }

    // 잡 결과를 확장점에 알린다(리그 v3). 통지 실패는 잡 결과·정산을 되돌리지 않는다 — 로그만 남긴다.
    private void notifyHooks(QuizGenerationJob job) {
        for (QuizGenerationHook hook : hooks) {
            try {
                if (job.getStatus() == QuizGenerationStatus.SUCCEEDED) {
                    hook.onSucceeded(job.getId(), job.getFolderId());
                } else {
                    hook.onFailed(job.getId());
                }
            } catch (RuntimeException e) {
                log.error("생성 잡 결과 통지 실패 [job={}, hook={}]", job.getId(), hook.getClass().getSimpleName(), e);
            }
        }
    }

    // 파일 하나의 처리 결과. 실패도 예외가 아니라 값으로 돌려준다 — Future 안에서 예외가 나면 CompletionException 으로
    // 감싸여 thenApply 콜백(잡 반영)을 건너뛰기 때문에, 부분 실패 정책을 지키려면 여기서 받아 둬야 한다.
    // topics 는 단계 경로(STAGED)의 청크=주제 구조 — 다른 경로는 빈 목록(DEV-627)
    // failure 는 Throwable — 파일 하나의 OOM 등 Error 도 그 파일 실패로 받아 다른 파일 결과를 살린다(DEV-623)
    private record FileOutcome(String fileId, Content content, List<QuizCommand> commands,
                               List<StagedGeneration.Topic> topics, Throwable failure) {

        static FileOutcome success(Content content, RouteResult result) {
            return new FileOutcome(content.getId(), content, result.commands(), result.topics(), null);
        }

        static FileOutcome failure(String fileId, Throwable failure) {
            return new FileOutcome(fileId, null, List.of(), List.of(), failure);
        }

        boolean succeeded() {
            return failure == null;
        }
    }

    // 파일 하나를 라우팅해 커맨드를 만든다. 잡 객체는 건드리지 않는다(상태 반영은 applyOutcome).
    // 가상 스레드에서 실행되지만 mdcTaskDecorator 가 제출 시점의 jobId 를 복사해 로그 문맥은 유지된다.
    // 파일 하나의 LLM 호출(개념 추출·요약·전사·문제 생성)을 Langfuse 트레이스 하나로 묶는다 — 파일별 비용·실패를
    // 한곳에서 본다(DEV-583). 실패는 아래에서 삼켜 FileOutcome 으로 돌려주므로 트레이스에는 따로 실패 코드를 남긴다.
    private FileOutcome processFile(QuizGenerationJob job, QuizGenerationJob.JobFile file,
                                    AtomicInteger savedProgress) {
        StagedProgress progress = new StagedProgress(
                percent -> reportProgress(job, file.getFileId(), percent, savedProgress));
        return fileTrace.inFileTrace(job.getId(), job.getMemberId(), file.getFileId(),
                () -> generateFile(job.getId(), file, progress));
    }

    // 파일 진행률 신호를 잡에 반영하고, 마지막 저장값보다 progressSaveStep 이상 오르면 진행률만 저장한다(DEV-655).
    // 저장 실패는 진행률 표시만 늦을 뿐이라 생성을 멈추지 않는다 — 파일 종료 저장(applyOutcome)이 이어서 따라잡는다
    private void reportProgress(QuizGenerationJob job, String fileId, int percent, AtomicInteger savedProgress) {
        synchronized (job) {
            job.fileProgressed(fileId, percent);
            int progress = job.getProgress();
            if (progress - savedProgress.get() < progressSaveStep) {
                return;
            }
            try {
                progressRepository.raiseProgress(job.getId(), progress);
                savedProgress.set(progress);
            } catch (RuntimeException e) {
                log.warn("잡 진행률 저장 실패 [job={}, progress={}]", job.getId(), progress, e);
            }
        }
    }

    private FileOutcome generateFile(String jobId, QuizGenerationJob.JobFile file, StagedProgress progress) {
        long startNanos = System.nanoTime();
        String routeTag = "unknown";
        String fileTypeTag = "unknown";
        try {
            Content content = contentRepository.findById(file.getFileId())
                    .orElseThrow(() -> new ContentNotFoundException(file.getFileId()));
            fileTypeTag = content.getFileType().name();
            // 라우팅 전에 남긴다 — 라우팅이 실패한 트레이스에도 문서 크기가 보이도록 (DEV-606)
            fileTrace.tagLlmInputTokens(content.getLlmInputTokens());
            // 파일 경계가 살아 있는 이 지점에서 커맨드에 출처를 태깅한다(DEV-373) —
            // 커맨드가 폴더 단위로 풀링된 뒤에는 어느 파일에서 왔는지 알 수 없다.
            GenerationRoute route = router.route(content);
            routeTag = route.name();
            fileTrace.tagRoute(route.name(), content.getFileType().name());
            log.info("퀴즈 생성 경로 [job={}, file={}, type={}, route={}]", jobId, file.getFileId(),
                    content.getFileType(), route);
            RouteResult generated = generateByRoute(route, content, progress);
            List<QuizCommand> commands = generated.commands().stream()
                    .map(command -> command.withSource(content.getId(), content.getName(), sourceTypeOf(content)))
                    .toList();
            recordFileDuration(startNanos, "succeeded", routeTag, fileTypeTag);
            return FileOutcome.success(content, new RouteResult(commands, generated.topics()));
        } catch (Throwable e) {
            log.error("파일 퀴즈 생성 실패: job={}, file={}", jobId, file.getFileId(), e);
            fileTrace.tagFailure(QuizGenerationFailureCode.from(e).name());
            recordFileDuration(startNanos, "failed", routeTag, fileTypeTag);
            return FileOutcome.failure(file.getFileId(), e);
        }
    }

    // 파일 소요 타이머 — 라우팅 전에 실패하면 route·file_type 은 unknown
    private void recordFileDuration(long startNanos, String result, String route, String fileType) {
        Timer.builder("quiz.generation.file")
                .description("파일 하나의 퀴즈 생성 소요(라우팅→커맨드)")
                .tags("result", result, "route", route, "file_type", fileType)
                .serviceLevelObjectives(Duration.ofSeconds(10), Duration.ofSeconds(30), Duration.ofSeconds(60),
                        Duration.ofSeconds(120), Duration.ofSeconds(180), Duration.ofSeconds(300), Duration.ofSeconds(600))
                .register(meterRegistry)
                .record(Duration.ofNanos(System.nanoTime() - startNanos));
    }

    // 파일 결과를 잡에 반영하고 저장한다. 여러 가상 스레드가 같은 잡 객체를 바꾸고 저장하므로 잡 객체로 직렬화한다 —
    // 저장이 findById 후 갱신이라 락 없이는 늦게 저장한 스레드가 먼저 반영된 파일 결과를 덮어쓴다.
    private void applyOutcome(QuizGenerationJob job, FileOutcome outcome, AtomicInteger savedProgress) {
        synchronized (job) {
            if (outcome.succeeded()) {
                job.fileSucceeded(outcome.fileId());
            } else {
                Throwable e = outcome.failure();
                job.fileFailed(outcome.fileId(), QuizGenerationFailureCode.from(e), failureMessageOf(e));
            }
            jobRepository.save(job);
            savedProgress.set(job.getProgress());
        }
    }

    // PostHog reason은 잡 failureCode의 소문자 — API 응답과 같은 사실을 같은 값으로 말한다 (DEV-470).
    // 파일 단계(전 파일 실패)·폴더 단계 모두 이 한 규칙이며, job.fail(...) 이후에 호출해야 한다.
    // 같은 reason이 실패 카운터 태그로도 남는다 — Grafana 알림·집계는 이 메트릭을 본다.
    // (요청 시점 거절의 stage=request 카운터는 ReviewService — 잡이 없어 이 경로를 타지 않는다.)
    private void recordFailure(QuizGenerationJob job) {
        String reason = reasonOf(job.getFailureCode());
        analytics.quizGenerationFailed(job.getMemberId(), reason);
        meterRegistry.counter("quiz.generation.failed", "stage", "job", "reason", reason).increment();
    }

    private static String reasonOf(QuizGenerationFailureCode code) {
        return code.name().toLowerCase(Locale.ROOT);
    }

    private static SourceType sourceTypeOf(Content content) {
        return content.isFromNotion() ? SourceType.NOTION : SourceType.FILE;
    }

    // 라우터가 정한 경로로 파일 하나의 커맨드를 만든다 — 예외는 파일 실패 정책이 받는다 (DEV-422)
    // 세마포어는 LLM 리프 호출에서만 잡는다. 파일 처리 전체를 감싸면 안에서 다시 퍼밋을 잡는 CLUSTER·PDF 경로와
    // 중첩되어 바깥이 퍼밋을 전부 쥔 채 안쪽을 기다리는 데드락이 난다. WHOLE_FILE 은 리프가 이 호출 자체라 여기서 잡는다.
    // 진행률은 단계 경로만 신호를 보낸다 — 다른 경로는 파일 종료 때만 오른다 (DEV-655)
    private RouteResult generateByRoute(GenerationRoute route, Content content, StagedProgress progress) {
        return switch (route) {
            case WHOLE_FILE -> RouteResult.of(limiter.run(() -> llmClient.generateQuizCommands(models.generation(),
                    quizSource(content), "")));
            case CLUSTER -> {
                logDroppedNotionImages(content);
                yield RouteResult.of(clusterGenerator.generate(content));
            }
            case PDF_SLICES -> RouteResult.of(pdfGenerator.generate(content));
            case PDF_TRANSCRIBE -> RouteResult.of(pdfTranscribeGenerator.generate(content));
            // 단계 경로만 청크=주제 구조를 함께 돌려준다 — 퀴즈는 주제·개념 ID 를 태깅한 채 펼쳐지고, 구조는 폴더와 함께 저장된다
            case STAGED -> {
                logDroppedNotionImages(content);
                StagedGeneration generation = stagedGenerator.generate(content, progress);
                yield new RouteResult(generation.quizzes(), generation.topics());
            }
        };
    }

    // 경로 하나의 생성 결과 — 커맨드와(단계 경로만) 주제 구조
    private record RouteResult(List<QuizCommand> commands, List<StagedGeneration.Topic> topics) {
        static RouteResult of(List<QuizCommand> commands) {
            return new RouteResult(commands, List.of());
        }
    }

    // 단계 경로의 청크=topic, 개념=concept 저장(DEV-626 스키마). ID 는 생성기가 미리 정한 것 — 퀴즈가 이미 그 ID 를 가리킨다.
    // 지식 유형은 트랙 라우터(DEV-630) 전까지 FACT 고정. 주제가 없는 잡(다른 경로)은 아무것도 쓰지 않는다
    private void saveTopics(String folderId, List<FileOutcome> outcomes) {
        Instant now = Instant.now();
        List<Topic> topics = new ArrayList<>();
        List<Concept> concepts = new ArrayList<>();
        for (FileOutcome outcome : outcomes) {
            for (StagedGeneration.Topic topic : outcome.topics()) {
                topics.add(Topic.createWithId(topic.id(), folderId, outcome.fileId(), topic.seq(), topic.title(),
                        topic.sourceText(), topic.knowledgeType(), now));
                for (StagedGeneration.TopicConcept concept : topic.concepts()) {
                    concepts.add(Concept.createWithId(concept.id(), topic.id(), concept.name(), concept.definition(),
                            now));
                }
            }
        }
        if (topics.isEmpty()) {
            return;
        }
        topicRepository.saveAll(topics);
        conceptRepository.saveAll(concepts);
        log.info("단계 주제 저장 [folder={}, topics={}, concepts={}]", folderId, topics.size(), concepts.size());
    }

    // 클러스터·단계 경로는 텍스트만 태우므로 노션에서 이관한 이미지는 버려진다(이미지→텍스트 정규화는 후속 티켓).
    // 몇 장이 빠졌는지 남겨 "노션 문서인데 문항이 부실하다"는 제보를 추적할 수 있게 한다 (DEV-422)
    private void logDroppedNotionImages(Content content) {
        if (!content.isFromNotion()) {
            return;
        }
        int images = notionImageRepository.findAllByFileIdOrderByImageOrderAsc(content.getId()).size();
        log.info("클러스터 경로는 노션 이미지를 첨부하지 않는다 [file={}, images={}]", content.getId(), images);
    }

    // 노션 유래 콘텐츠면 이관된 이미지를 등장 순서대로 실어 보낸다. 첨부 가능 여부·상한은 어댑터가 판단한다.
    private QuizSourceDocument quizSource(Content content) {
        if (!content.isFromNotion()) {
            return QuizSourceDocument.withoutImages(content.getUrl());
        }
        List<QuizSourceImage> images = notionImageRepository
                .findAllByFileIdOrderByImageOrderAsc(content.getId()).stream()
                .map(image -> new QuizSourceImage(
                        image.getUrl(), image.getImageType(), image.getImageSize(), image.getImageOrder(),
                        image.isDownscaled()))
                .toList();
        return new QuizSourceDocument(content.getUrl(), images);
    }

    // 전 파일이 같은 사유로 실패했으면 그 사유를 그대로 노출해 원인(예: 빈 원본 자료)을 알 수 있게 한다.
    private static String overallFailureMessage(QuizGenerationJob job) {
        List<String> distinctReasons = job.failedFileDetails().stream()
                .map(QuizGenerationJob.FailedFile::errorMessage).distinct().toList();
        return distinctReasons.size() == 1 ? distinctReasons.get(0) : "모든 파일에서 퀴즈 생성에 실패했습니다.";
    }

    // 생성 결과는 전 문항이 유효한 객관식 보기를 가져야 한다 — 하나라도 누락/불량이면 잡을 실패시켜 재시도한다.
    private void requireValidChoices(List<QuizCommand> commands) {
        if (commands.isEmpty() || commands.stream().anyMatch(command -> !command.hasValidChoices())) {
            throw new InvalidQuizChoicesException();
        }
    }
}
