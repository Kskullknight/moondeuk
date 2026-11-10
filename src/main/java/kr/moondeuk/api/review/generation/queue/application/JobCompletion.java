package kr.moondeuk.api.review.generation.queue.application;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import kr.moondeuk.api.billing.application.GenerationBillingService;
import kr.moondeuk.api.push.application.PushRescheduler;
import kr.moondeuk.api.review.generation.application.FolderTitleGenerator;
import kr.moondeuk.api.review.generation.domain.QuizGenerationFailureCode;
import kr.moondeuk.api.review.generation.domain.QuizGenerationFileStatus;
import kr.moondeuk.api.review.generation.domain.QuizGenerationJob;
import kr.moondeuk.api.review.generation.domain.QuizGenerationMode;
import kr.moondeuk.api.review.generation.domain.QuizGenerationStatus;
import kr.moondeuk.api.review.generation.domain.QuizGenerationSucceededEvent;
import kr.moondeuk.api.review.generation.queue.repository.QueueJobRepository;
import kr.moondeuk.api.review.generation.queue.repository.QueueJobRepository.FailedUnits;
import kr.moondeuk.api.review.generation.repository.QuizGenerationJobRepository;
import kr.moondeuk.api.review.quiz.domain.QuizCommand;
import kr.moondeuk.api.review.quiz.domain.QuizFolder;
import kr.moondeuk.api.review.quiz.domain.SourceType;
import kr.moondeuk.api.review.quiz.repository.GeneratingFolderRepository;
import kr.moondeuk.api.review.quiz.repository.QuizFolderRepository;
import kr.moondeuk.api.review.report.application.FolderReportTracker;
import kr.moondeuk.api.shared.analytics.PostHogAnalytics;
import lombok.extern.slf4j.Slf4j;

// 큐 경로 잡 마무리(DEV-694) — 파일이 끝날 때마다 불리고, 모든 파일이 끝났으면 잡을 한 번만 종결한다(RUNNING → SUCCEEDED/FAILED
// 조건부 UPDATE 의 승자). 승자만 정산·완료 사건·푸시·분석 이벤트를 낸다 — 몇 번 불려도(재전달·정체 감시) 효과는 한 번이다.
// - 성공(파일 하나라도 성공): 이미지 자동 명명이면 AI 제목, 실패 파일 소스 제거, 생성 중 표식 해제, 실패 파일분 환불.
//   문항은 이미 묶음마다 공개됐다(카드도 그때 만들었다). 표식이 풀린 뒤 회독 완료를 한 번 판정한다(DEV-698).
// - 전부 실패: 폴더 soft delete(문항 0 개), 잡 실패(파일 사유가 하나로 모이면 그 사유), 전액 환불.
// 폴더 애그리거트 save 는 쓰지 않는다 — 이름·소스·표식은 GeneratingFolderRepository 의 조건부 쓰기로만.
// 완료 로그엔 실패로 흘린 단위 수(failedUnits: 창·청크·묶음 FAILED)를 싣고, 성공인데 그 수가 있으면 job_partial 로 센다(DEV-705) —
// "성공했지만 문항이 빠진" 문제집을 로그 한 줄·지표 하나로 찾기 위해. 집계 실패는 종결·정산을 막지 않는다.
@Slf4j
@Component
public class JobCompletion {

    private final QueueJobRepository queueJobs;
    private final QuizGenerationJobRepository jobRepository;
    private final QuizFolderRepository folderRepository;
    private final GeneratingFolderRepository generatingFolders;
    private final FolderTitleGenerator titleGenerator;
    private final GenerationBillingService billing;
    private final PostHogAnalytics analytics;
    private final PushRescheduler pushRescheduler;
    private final FolderReportTracker folderReportTracker;
    private final ApplicationEventPublisher eventPublisher;
    private final MeterRegistry meterRegistry;
    private final QueueMetrics metrics;
    private final TransactionTemplate transaction;

    public JobCompletion(QueueJobRepository queueJobs, QuizGenerationJobRepository jobRepository,
                         QuizFolderRepository folderRepository, GeneratingFolderRepository generatingFolders,
                         FolderTitleGenerator titleGenerator, GenerationBillingService billing,
                         PostHogAnalytics analytics, PushRescheduler pushRescheduler,
                         FolderReportTracker folderReportTracker, ApplicationEventPublisher eventPublisher,
                         MeterRegistry meterRegistry, QueueMetrics metrics,
                         PlatformTransactionManager transactionManager) {
        this.queueJobs = queueJobs;
        this.jobRepository = jobRepository;
        this.folderRepository = folderRepository;
        this.generatingFolders = generatingFolders;
        this.titleGenerator = titleGenerator;
        this.billing = billing;
        this.analytics = analytics;
        this.pushRescheduler = pushRescheduler;
        this.folderReportTracker = folderReportTracker;
        this.eventPublisher = eventPublisher;
        this.meterRegistry = meterRegistry;
        this.metrics = metrics;
        this.transaction = new TransactionTemplate(transactionManager);
    }

    public void complete(String jobId) {
        if (queueJobs.countPendingFiles(jobId) > 0) {
            return;
        }
        Optional<QuizGenerationJob> found = jobRepository.findById(jobId);
        if (found.isEmpty() || found.get().getStatus() != QuizGenerationStatus.RUNNING) {
            return;
        }
        QuizGenerationJob job = found.get();
        if (job.hasAnySucceededFile()) {
            succeed(job);
        } else {
            fail(job);
        }
    }

    private void succeed(QuizGenerationJob job) {
        String folderId = job.getFolderId();
        // 워커 스레드는 요청 트랜잭션(OSIV)이 없다 — 폴더의 문항 컬렉션(LAZY)을 읽는 동안 트랜잭션을 연다
        QuizFolder folder = transaction.execute(status -> folderRepository.findById(folderId).orElse(null));
        String title = finalTitle(job, folder);
        List<String> failedFileIds = job.getFiles().stream()
                .filter(file -> file.getStatus() == QuizGenerationFileStatus.FAILED)
                .map(QuizGenerationJob.JobFile::getFileId)
                .toList();
        Boolean won = transaction.execute(status -> {
            if (!queueJobs.succeed(job.getId(), title)) {
                return false;
            }
            generatingFolders.removeSources(folderId, failedFileIds);
            if (folder != null && !title.equals(folder.getName())) {
                generatingFolders.rename(folderId, title);
            }
            generatingFolders.releaseGenerating(folderId, job.getId());
            return true;
        });
        if (!Boolean.TRUE.equals(won)) {
            return;
        }
        int quizCount = folder == null ? 0 : folder.getQuizzes().size();
        FailedUnits failedUnits = failedUnits(job.getId());
        log.info("큐 생성 잡 성공 [job={}, folder={}, quizzes={}, failedFiles={}, failedUnits={}, failedWindows={}, "
                        + "failedChunks={}, failedBatches={}]", job.getId(), folderId, quizCount, failedFileIds.size(),
                failedUnits.total(), failedUnits.windows(), failedUnits.chunks(), failedUnits.batches());
        if (failedUnits.total() > 0) {
            metrics.jobPartial();
        }
        // 생성 중 채점은 판정을 건너뛰었다 — 다 풀어 둔 문제집은 더 풀 문제가 없어 채점이 안 오므로 여기서 판정한다(DEV-698).
        // 표식 해제가 커밋된 뒤라야 판정이 생성 중으로 보지 않는다
        quietly("회독 판정", () -> folderReportTracker.trackFolder(folderId));
        quietly("완료 사건", () -> eventPublisher.publishEvent(new QuizGenerationSucceededEvent(job.getId(),
                job.getMemberId(), folderId, title, QuizGenerationMode.GENERATE)));
        quietly("분석 이벤트", () -> analytics.quizGenerationCompleted(job.getMemberId(), quizCount,
                elapsed(job).toMillis() / 1000.0, sourceTypeOf(job, folder)));
        quietly("푸시 예약", () -> pushRescheduler.scheduleImmediate(job.getMemberId()));
        recordDuration(job, "succeeded");
        billing.settle(job.getMemberId(), job.getId(), job.refundableCredits());
    }

    private void fail(QuizGenerationJob job) {
        QuizGenerationFailureCode code = job.overallFailureCode();
        String message = overallFailureMessage(job);
        String folderId = job.getFolderId();
        Boolean won = transaction.execute(status -> {
            if (!queueJobs.fail(job.getId(), code, message)) {
                return false;
            }
            if (folderId != null) {
                folderRepository.findById(folderId).ifPresent(folderRepository::delete);
                generatingFolders.releaseGenerating(folderId, job.getId());
            }
            return true;
        });
        if (!Boolean.TRUE.equals(won)) {
            return;
        }
        String reason = code.name().toLowerCase(Locale.ROOT);
        FailedUnits failedUnits = failedUnits(job.getId());
        log.info("큐 생성 잡 실패 [job={}, reason={}, failedUnits={}, failedWindows={}, failedChunks={}, failedBatches={}]",
                job.getId(), reason, failedUnits.total(), failedUnits.windows(), failedUnits.chunks(),
                failedUnits.batches());
        quietly("분석 이벤트", () -> analytics.quizGenerationFailed(job.getMemberId(), reason));
        meterRegistry.counter("quiz.generation.failed", "stage", "job", "reason", reason).increment();
        recordDuration(job, "failed");
        billing.settle(job.getMemberId(), job.getId(), job.totalCredits());
    }

    // 이미지 자동 명명만 AI 제목(DEV-567) — 제목 생성은 실패해도 원래 이름을 돌려준다
    private String finalTitle(QuizGenerationJob job, QuizFolder folder) {
        if (!job.shouldAutoTitle() || folder == null) {
            return job.getFolderName();
        }
        List<QuizCommand> commands = folder.getQuizzes().stream()
                .map(quiz -> new QuizCommand(quiz.getQuestion(), quiz.getAnswer(), quiz.getChoices()))
                .toList();
        return titleGenerator.generate(job.getFolderName(), commands);
    }

    // 기존 경로와 같은 규칙 — 노션 소스가 하나라도 있으면 notion, 아니면 클라이언트가 선언한 출처
    private static String sourceTypeOf(QuizGenerationJob job, QuizFolder folder) {
        boolean notion = folder != null && folder.getSources().stream()
                .anyMatch(source -> source.sourceType() == SourceType.NOTION);
        return notion ? "notion" : job.getSource().analyticsValue();
    }

    // 전 파일이 같은 사유로 실패했으면 그 사유를 그대로 노출 — 기존 경로(QuizGenerationService)와 같은 문구 규칙
    private static String overallFailureMessage(QuizGenerationJob job) {
        List<String> reasons = job.failedFileDetails().stream()
                .map(QuizGenerationJob.FailedFile::errorMessage).distinct().toList();
        return reasons.size() == 1 ? reasons.get(0) : "모든 파일에서 퀴즈 생성에 실패했습니다.";
    }

    private void recordDuration(QuizGenerationJob job, String result) {
        Timer.builder("quiz.generation.job")
                .description("퀴즈 생성 잡 소요(run→succeed/fail)")
                .tags("result", result, "source", job.getSource().analyticsValue())
                .serviceLevelObjectives(Duration.ofSeconds(30), Duration.ofSeconds(60), Duration.ofSeconds(120),
                        Duration.ofSeconds(180), Duration.ofSeconds(300), Duration.ofSeconds(600), Duration.ofSeconds(900))
                .register(meterRegistry)
                .record(elapsed(job));
    }

    private static Duration elapsed(QuizGenerationJob job) {
        return Duration.between(job.getCreatedAt(), Instant.now());
    }

    // 실패 단위 집계는 로그·지표용 — 실패해도 종결·정산을 막지 않는다
    private FailedUnits failedUnits(String jobId) {
        try {
            return queueJobs.countFailedUnits(jobId);
        } catch (RuntimeException e) {
            log.warn("큐 잡 실패 단위 집계 실패 [job={}]", jobId, e);
            return new FailedUnits(0, 0, 0);
        }
    }

    // 부가 효과는 정산을 막지 않는다
    private static void quietly(String what, Runnable action) {
        try {
            action.run();
        } catch (RuntimeException e) {
            log.error("큐 잡 마무리 부가 효과 실패: {}", what, e);
        }
    }
}
