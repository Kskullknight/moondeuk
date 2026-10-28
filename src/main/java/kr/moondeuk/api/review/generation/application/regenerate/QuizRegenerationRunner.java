package kr.moondeuk.api.review.generation.application.regenerate;

import kr.moondeuk.api.push.application.PushRescheduler;
import kr.moondeuk.api.review.generation.application.regenerate.RegenerationPlan.TopicPlan;
import kr.moondeuk.api.review.generation.application.regenerate.RegenerationPlan.TopicResult;
import kr.moondeuk.api.review.generation.application.regenerate.RegenerationSourceResolver.Source;
import kr.moondeuk.api.review.generation.domain.QuizGenerationFailureCode;
import kr.moondeuk.api.review.generation.domain.QuizGenerationJob;
import kr.moondeuk.api.review.generation.domain.QuizGenerationMode;
import kr.moondeuk.api.review.generation.domain.QuizGenerationSucceededEvent;
import kr.moondeuk.api.review.generation.repository.QuizGenerationJobRepository;
import kr.moondeuk.api.review.quiz.domain.QuizCommand;
import kr.moondeuk.api.review.quiz.domain.QuizFolder;
import kr.moondeuk.api.review.quiz.repository.QuizFolderRepository;
import kr.moondeuk.api.review.report.application.ReportAccessPolicy;
import kr.moondeuk.api.review.report.domain.FolderReport;
import kr.moondeuk.api.review.report.domain.FolderReportRepository;
import kr.moondeuk.api.review.report.domain.ReportFreeTrialRepository;
import kr.moondeuk.api.review.topic.domain.Concept;
import lombok.extern.slf4j.Slf4j;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.core.task.TaskExecutor;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 약점 재생성 비동기 실행(DEV-634). 서비스와 별개 빈이어야 @Async 프록시가 걸린다(self-invocation 회피).
 *
 * <p>흐름: 잡 RUNNING → 약점 분석(계획) → 주제별 생성(가상 스레드 팬아웃, 하나라도 실패하면 전체 실패) → 교체 트랜잭션(잡 SUCCEEDED 포함) →
 * 즉시 발사 예약·완료 사건. 진행률은 분석 뒤 10, 주제가 끝날 때마다 10 + 85 × 끝난 주제 / 주제 수, 성공 시 100.
 *
 * <p>실패(LLM 예외·0문항 REGENERATION_EMPTY·교체 예외)는 잡 FAILED 와 함께 폴더 선점을 푼다 — 교체는 한 트랜잭션이라 폴더는
 * 재생성 전 그대로다. 성공하면 선점은 SUCCEEDED 잡을 가리킨 채 남는다(끝난 잡이라 다음 선점이 통과한다).
 * 크레딧은 쓰지 않는다(빌링 미호출).
 */
@Slf4j
@Service
public class QuizRegenerationRunner {

    static final String MDC_JOB_ID = "jobId";
    static final int PROGRESS_PLANNED = 10;
    static final int PROGRESS_GENERATION_SPAN = 85;
    static final String EMPTY_MESSAGE = "새 문항이 만들어지지 않았습니다.";

    private final QuizGenerationJobRepository jobRepository;
    private final WeakConceptAnalyzer analyzer;
    private final RegenerationTopicGenerator generator;
    private final RegenerationSourceResolver sourceResolver;
    private final RegenerationCommitter committer;
    private final QuizFolderRepository quizFolderRepository;
    private final FolderReportRepository folderReportRepository;
    private final ReportFreeTrialRepository freeTrialRepository;
    private final ReportAccessPolicy accessPolicy;
    private final ApplicationEventPublisher eventPublisher;
    private final PushRescheduler pushRescheduler;
    private final TaskExecutor executor;
    private final TransactionTemplate readTransaction;

    public QuizRegenerationRunner(QuizGenerationJobRepository jobRepository, WeakConceptAnalyzer analyzer,
                                  RegenerationTopicGenerator generator, RegenerationSourceResolver sourceResolver,
                                  RegenerationCommitter committer,
                                  QuizFolderRepository quizFolderRepository,
                                  FolderReportRepository folderReportRepository,
                                  ReportFreeTrialRepository freeTrialRepository, ReportAccessPolicy accessPolicy,
                                  ApplicationEventPublisher eventPublisher, PushRescheduler pushRescheduler,
                                  @Qualifier("virtualTaskExecutor") TaskExecutor executor,
                                  PlatformTransactionManager transactionManager) {
        this.jobRepository = jobRepository;
        this.analyzer = analyzer;
        this.generator = generator;
        this.sourceResolver = sourceResolver;
        this.committer = committer;
        this.quizFolderRepository = quizFolderRepository;
        this.folderReportRepository = folderReportRepository;
        this.freeTrialRepository = freeTrialRepository;
        this.accessPolicy = accessPolicy;
        this.eventPublisher = eventPublisher;
        this.pushRescheduler = pushRescheduler;
        this.executor = executor;
        this.readTransaction = new TransactionTemplate(transactionManager);
        this.readTransaction.setReadOnly(true);
    }

    @Async
    public void regenerateAsync(String jobId) {
        MDC.put(MDC_JOB_ID, jobId);
        try {
            QuizGenerationJob job = jobRepository.findById(jobId).orElse(null);
            if (job == null) {
                log.warn("재생성 대상 잡이 사라졌습니다: {}", jobId);
                return;
            }
            regenerate(job);
        } finally {
            MDC.remove(MDC_JOB_ID);
        }
    }

    private void regenerate(QuizGenerationJob job) {
        String folderId = job.getTargetFolderId();
        RegenerationPlan plan;
        int quizCount;
        boolean empty = false;
        try {
            // RUNNING 저장도 try 안 — 여기서 실패해도 잡이 PENDING 으로 남아 선점을 쥐지 않게 실패·해제 경로를 탄다
            job.run();
            jobRepository.save(job);
            // 폴더 도메인은 lazy 컬렉션을 매핑하므로 읽기 트랜잭션 안에서 만든다(비동기 스레드에는 OSIV 세션이 없다)
            QuizFolder folder = readTransaction.execute(status -> quizFolderRepository.findById(folderId)
                    .orElseThrow(() -> new IllegalStateException("재생성 대상 폴더가 없습니다: " + folderId)));
            FolderReport report = folderReportRepository.findById(job.getSourceReportId())
                    .orElseThrow(() -> new IllegalStateException("재생성 기준 리포트가 없습니다: " + job.getSourceReportId()));
            List<FolderReport> history = folderReportRepository.findAllByFolderId(folderId);
            plan = analyzer.analyze(folder, report, history);
            // 재생성 퀴즈의 출처(DEV-679) — 주제의 file_id 로 기존 퀴즈 스냅샷·콘텐츠 행에서 찾아 생성 결과에 태깅한다
            Map<String, Source> sources = sourceResolver.resolve(folder,
                    plan.topics().stream().map(TopicPlan::topic).toList());
            job.progressTo(PROGRESS_PLANNED);
            jobRepository.save(job);

            List<TopicResult> results = generateTopics(job, plan, sources, report.getId());
            List<QuizCommand> quizzes = new ArrayList<>();
            List<Concept> newConcepts = new ArrayList<>();
            for (TopicResult result : results) {
                quizzes.addAll(result.quizzes());
                newConcepts.addAll(result.newConcepts());
            }
            if (quizzes.isEmpty()) {
                empty = true;
            } else {
                String memberId = job.getMemberId();
                boolean consumeFreeTrial = !accessPolicy.isPremium(memberId)
                        && freeTrialRepository.findReportId(memberId).map(report.getId()::equals).orElse(false);
                // 잡 SUCCEEDED 저장까지 교체 트랜잭션 안 — 잡 저장이 실패하면 교체도 되돌아가고 아래 catch 가 FAILED·선점 해제
                committer.commit(new RegenerationCommitter.Commit(folderId, quizzes, newConcepts, consumeFreeTrial,
                        memberId, Instant.now()), job);
            }
            quizCount = quizzes.size();
        } catch (Exception e) {
            Throwable cause = e instanceof CompletionException && e.getCause() != null ? e.getCause() : e;
            failAndRelease(job, QuizGenerationFailureCode.from(cause),
                    cause.getMessage() != null ? cause.getMessage() : "퀴즈 재생성에 실패했습니다.", cause);
            return;
        }
        if (empty) {
            // try 밖 — 실패 처리가 한 번만 돈다
            failAndRelease(job, QuizGenerationFailureCode.REGENERATION_EMPTY, EMPTY_MESSAGE, null);
            return;
        }

        // 교체·잡 성공이 커밋된 뒤 — 아래 부가 작업이 실패해도 잡을 실패로 돌리지 않는다
        log.info("약점 재생성 완료 [job={}, folder={}, W={}, N={}, weakSlots={}, normalSlots={}, vocabSeats={}, "
                        + "quizzes={}]", job.getId(), folderId, plan.weakCount(), plan.targetCount(), plan.weakSlots(),
                plan.normalSlots(), plan.vocabSeats(), quizCount);
        try {
            // 새 카드는 즉시 due — 다음 발사 틱에 잠금화면을 깨운다(일반 생성과 같다, DEV-528)
            pushRescheduler.scheduleImmediate(job.getMemberId());
        } catch (Exception e) {
            log.error("재생성 즉시 발사 예약 실패: jobId={}", job.getId(), e);
        }
        try {
            eventPublisher.publishEvent(new QuizGenerationSucceededEvent(job.getId(), job.getMemberId(), folderId,
                    job.getFolderName(), QuizGenerationMode.REGENERATE));
        } catch (Exception e) {
            log.error("재생성 완료 사건 발행 실패: jobId={}", job.getId(), e);
        }
    }

    // 주제마다 가상 스레드로 생성 — 하나라도 예외면 join 이 CompletionException 으로 던진다(호출 측이 원인을 꺼낸다).
    // 주제가 끝날 때마다 진행률을 올려 저장한다(잡 잠금 안 — 동시에 끝난 주제끼리 저장이 겹치지 않게)
    private List<TopicResult> generateTopics(QuizGenerationJob job, RegenerationPlan plan,
                                             Map<String, Source> sources, String seed) {
        List<TopicPlan> topics = plan.topics();
        AtomicInteger done = new AtomicInteger();
        List<CompletableFuture<TopicResult>> futures = topics.stream()
                .map(topic -> CompletableFuture
                        .supplyAsync(() -> withSource(generator.generate(topic, seed),
                                sources.get(topic.topic().getFileId())), executor)
                        .thenApply(result -> {
                            reportProgress(job, done.incrementAndGet(), topics.size());
                            return result;
                        }))
                .toList();
        return futures.stream().map(CompletableFuture::join).toList();
    }

    // 주제의 파일 출처를 그 주제 문항 전부에 태깅한다 — 출처를 못 찾은 파일(콘텐츠 삭제 등)은 그대로 둔다
    private static TopicResult withSource(TopicResult result, Source source) {
        return new TopicResult(RegenerationSourceResolver.tag(result.quizzes(), source), result.newConcepts());
    }

    private void reportProgress(QuizGenerationJob job, int done, int total) {
        synchronized (job) {
            job.progressTo(PROGRESS_PLANNED + PROGRESS_GENERATION_SPAN * done / total);
            try {
                jobRepository.save(job);
            } catch (RuntimeException e) {
                // 진행률 표시만 늦을 뿐 — 생성을 멈추지 않는다
                log.warn("재생성 진행률 저장 실패 [job={}, progress={}]", job.getId(), job.getProgress(), e);
            }
        }
    }

    // 실패 저장 → 선점 해제(저장이 실패해도 해제는 시도한다). 해제가 실패해도 잡이 FAILED 로 저장됐으면 다음 선점은 통과한다
    // (끝난 잡을 가리키는 선점은 덮어쓴다). 어떤 예외도 밖으로 내보내지 않는다 — 저장 실패로 남은 RUNNING 행은 재기동 복구가 정리한다
    private void failAndRelease(QuizGenerationJob job, QuizGenerationFailureCode code, String message,
                                Throwable cause) {
        log.warn("약점 재생성 실패 [job={}, folder={}, code={}]", job.getId(), job.getTargetFolderId(), code, cause);
        try {
            synchronized (job) {
                job.fail(code, message);
                jobRepository.save(job);
            }
        } catch (RuntimeException e) {
            log.error("재생성 실패 상태 저장 실패 [job={}, folder={}]", job.getId(), job.getTargetFolderId(), e);
        } finally {
            try {
                quizFolderRepository.releaseRegeneration(job.getTargetFolderId(), job.getId());
            } catch (Exception e) {
                log.warn("재생성 선점 해제 실패 [job={}, folder={}]", job.getId(), job.getTargetFolderId(), e);
            }
        }
    }
}
