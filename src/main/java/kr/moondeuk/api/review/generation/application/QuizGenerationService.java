package kr.moondeuk.api.review.generation.application;

import kr.moondeuk.api.review.reviewcard.application.ReviewCardService;

import kr.moondeuk.api.billing.application.GenerationBillingService;
import kr.moondeuk.api.content.domain.Content;
import kr.moondeuk.api.review.generation.application.cluster.ClusterFileQuizGenerator;
import kr.moondeuk.api.review.generation.exception.ContentNotFoundException;
import kr.moondeuk.api.review.generation.exception.InvalidQuizChoicesException;
import kr.moondeuk.api.content.repository.ContentRepository;
import kr.moondeuk.api.content.repository.NotionImageRepository;
import kr.moondeuk.api.review.generation.infrastructure.ai.QuizSourceDocument;
import kr.moondeuk.api.review.generation.infrastructure.ai.QuizSourceImage;
import kr.moondeuk.api.review.quiz.domain.Quiz;
import kr.moondeuk.api.review.quiz.domain.QuizCommand;
import kr.moondeuk.api.review.quiz.domain.QuizFolder;
import kr.moondeuk.api.review.quiz.domain.QuizFolderSource;
import kr.moondeuk.api.review.quiz.domain.SourceType;
import kr.moondeuk.api.review.generation.domain.QuizGenerationFailureCode;
import kr.moondeuk.api.review.generation.domain.QuizGenerationJob;
import kr.moondeuk.api.review.generation.domain.QuizGenerationStatus;
import kr.moondeuk.api.review.quiz.repository.QuizFolderRepository;
import kr.moondeuk.api.review.generation.repository.QuizGenerationJobRepository;
import io.micrometer.core.instrument.MeterRegistry;
import kr.moondeuk.api.review.generation.infrastructure.ai.LlmClient;
import kr.moondeuk.api.push.application.PushRescheduler;
import kr.moondeuk.api.shared.analytics.PostHogAnalytics;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.slf4j.MDC;

// 파일 여러 개 → 폴더 1개 파이프라인(DEV-248). 파일별로 독립 시도 — 부분 실패 정책.
// 단계별 잡 저장은 각각 짧은 트랜잭션 — 내부 LLM 장시간 호출이 있으므로 전체를 한 트랜잭션으로 묶지 않는다.
@Slf4j
@Service
public class QuizGenerationService {

    static final String MDC_JOB_ID = "jobId";

    private final QuizGenerationJobRepository jobRepository;
    private final QuizFolderRepository folderRepository;
    private final ContentRepository contentRepository;
    private final NotionImageRepository notionImageRepository;
    private final LlmClient llmClient;
    private final ReviewCardService reviewCardService;
    private final PostHogAnalytics analytics;
    private final GenerationBillingService generationBillingService;
    private final GenerationRouter router;
    private final ClusterFileQuizGenerator clusterGenerator;
    private final SlicedPdfQuizGenerator pdfGenerator;
    private final PdfTranscribeQuizGenerator pdfTranscribeGenerator;
    private final MeterRegistry meterRegistry;
    private final PushRescheduler pushRescheduler;

    public QuizGenerationService(QuizGenerationJobRepository jobRepository,
                                 QuizFolderRepository folderRepository,
                                 ContentRepository contentRepository,
                                 NotionImageRepository notionImageRepository,
                                 @Qualifier("sdkBedrockLlmClient") LlmClient llmClient,
                                 ReviewCardService reviewCardService,
                                 PostHogAnalytics analytics,
                                 GenerationBillingService generationBillingService,
                                 GenerationRouter router,
                                 ClusterFileQuizGenerator clusterGenerator,
                                 SlicedPdfQuizGenerator pdfGenerator,
                                 PdfTranscribeQuizGenerator pdfTranscribeGenerator,
                                 MeterRegistry meterRegistry,
                                 PushRescheduler pushRescheduler) {
        this.jobRepository = jobRepository;
        this.folderRepository = folderRepository;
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
        this.meterRegistry = meterRegistry;
        this.pushRescheduler = pushRescheduler;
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
        job.run();
        jobRepository.save(job);

        // 파일별로 독립 시도 — 하나가 실패해도 나머지는 계속 (부분 실패 정책)
        boolean anyNotion = false;
        List<QuizCommand> commands = new ArrayList<>();
        Map<String, Content> loadedContents = new HashMap<>();
        for (QuizGenerationJob.JobFile file : job.getFiles()) {
            try {
                Content content = contentRepository.findById(file.getFileId())
                        .orElseThrow(() -> new ContentNotFoundException(file.getFileId()));
                if (content.isFromNotion()) {
                    anyNotion = true;
                }
                // 파일 경계가 살아 있는 이 지점에서 커맨드에 출처를 태깅한다(DEV-373) —
                // 커맨드가 폴더 단위로 풀링된 뒤에는 어느 파일에서 왔는지 알 수 없다.
                GenerationRoute route = router.route(content);
                log.info("퀴즈 생성 경로 [job={}, file={}, type={}, route={}]", jobId, file.getFileId(),
                        content.getFileType(), route);
                commands.addAll(generateByRoute(route, content).stream()
                        .map(command -> command.withSource(
                                content.getId(), content.getName(), sourceTypeOf(content)))
                        .toList());
                loadedContents.put(content.getId(), content);
                job.fileSucceeded(file.getFileId());
            } catch (Exception e) {
                log.error("파일 퀴즈 생성 실패: job={}, file={}", jobId, file.getFileId(), e);
                job.fileFailed(file.getFileId(), QuizGenerationFailureCode.from(e),
                        e.getMessage() != null ? e.getMessage() : "퀴즈 생성에 실패했습니다.");
            }
            jobRepository.save(job);
        }

        if (!job.hasAnySucceededFile()) {
            job.fail(job.overallFailureCode(), overallFailureMessage(job));
            jobRepository.save(job);
            recordFailure(job);
            generationBillingService.settle(job.getMemberId(), job.getId(), job.getFiles().size(), 0);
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
            QuizFolder folder = QuizFolder.create(job.getMemberId(), job.getFolderName(),
                    sources, commands).folder();
            folderRepository.save(folder);
            reviewCardService.initializeCards(
                    folder.getQuizzes().stream().map(Quiz::getId).toList(), Instant.now());
            job.succeed(folder.getId());
            double durationSeconds = (System.nanoTime() - startNanos) / 1_000_000_000.0;
            // 노션은 서버가 콘텐츠로 판정하므로 우선. 아니면 클라이언트가 선언한 출처(file·image)를 그대로 계측한다(DEV-571).
            String sourceType = anyNotion ? "notion" : job.getSource().analyticsValue();
            analytics.quizGenerationCompleted(job.getMemberId(), folder.getQuizzes().size(),
                    durationSeconds, sourceType);
            // 새 카드는 즉시 due — 앱이 죽어 있어도 다음 발사 틱에 푸시로 잠금화면을 깨운다 (DEV-528)
            pushRescheduler.scheduleImmediate(job.getMemberId());
        } catch (Exception e) {
            log.error("퀴즈 폴더 생성 실패: {}", jobId, e);
            job.fail(QuizGenerationFailureCode.from(e),
                    e.getMessage() != null ? e.getMessage() : "퀴즈 생성에 실패했습니다.");
            recordFailure(job);
        }
        jobRepository.save(job);
        // 정산 — 실패 파일분을 차감된 버킷으로 환불한다. 잡 상태 저장 후 수행해
        // 정산 실패가 잡 결과를 깨지 않게 한다.
        generationBillingService.settle(job.getMemberId(), job.getId(), job.getFiles().size(),
                job.getStatus() == QuizGenerationStatus.SUCCEEDED ? job.succeededFileIds().size() : 0);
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
    private List<QuizCommand> generateByRoute(GenerationRoute route, Content content) {
        return switch (route) {
            case V4 -> llmClient.generateQuizCommands(quizSource(content), "");
            case CLUSTER -> {
                logDroppedNotionImages(content);
                yield clusterGenerator.generate(content);
            }
            case PDF_SLICES -> pdfGenerator.generate(content);
            case PDF_TRANSCRIBE -> pdfTranscribeGenerator.generate(content);
        };
    }

    // 클러스터 경로는 텍스트만 태우므로 노션에서 이관한 이미지는 버려진다(이미지→텍스트 정규화는 후속 티켓).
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
