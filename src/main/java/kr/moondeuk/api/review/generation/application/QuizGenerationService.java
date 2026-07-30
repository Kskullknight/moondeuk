package kr.moondeuk.api.review.generation.application;

import kr.moondeuk.api.review.reviewcard.application.ReviewCardService;

import kr.moondeuk.api.content.domain.Content;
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
import kr.moondeuk.api.review.generation.domain.QuizGenerationJob;
import kr.moondeuk.api.review.quiz.repository.QuizFolderRepository;
import kr.moondeuk.api.review.generation.repository.QuizGenerationJobRepository;
import kr.moondeuk.api.review.generation.infrastructure.ai.LlmClient;
import kr.moondeuk.api.shared.analytics.PostHogAnalytics;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

// 파일 여러 개 → 폴더 1개 파이프라인(DEV-248). 파일별로 독립 시도 — 부분 실패 정책.
// 단계별 잡 저장은 각각 짧은 트랜잭션 — 내부 LLM 장시간 호출이 있으므로 전체를 한 트랜잭션으로 묶지 않는다.
@Slf4j
@Service
public class QuizGenerationService {

    private final QuizGenerationJobRepository jobRepository;
    private final QuizFolderRepository folderRepository;
    private final ContentRepository contentRepository;
    private final NotionImageRepository notionImageRepository;
    private final LlmClient llmClient;
    private final ReviewCardService reviewCardService;
    private final PostHogAnalytics analytics;

    public QuizGenerationService(QuizGenerationJobRepository jobRepository,
                                 QuizFolderRepository folderRepository,
                                 ContentRepository contentRepository,
                                 NotionImageRepository notionImageRepository,
                                 @Qualifier("sdkBedrockLlmClient") LlmClient llmClient,
                                 ReviewCardService reviewCardService,
                                 PostHogAnalytics analytics) {
        this.jobRepository = jobRepository;
        this.folderRepository = folderRepository;
        this.contentRepository = contentRepository;
        this.notionImageRepository = notionImageRepository;
        this.llmClient = llmClient;
        this.reviewCardService = reviewCardService;
        this.analytics = analytics;
    }

    @Async
    public void generateAsync(String jobId) {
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
        for (QuizGenerationJob.JobFile file : job.getFiles()) {
            try {
                Content content = contentRepository.findById(file.getFileId())
                        .orElseThrow(() -> new ContentNotFoundException(file.getFileId()));
                if (content.isFromNotion()) {
                    anyNotion = true;
                }
                commands.addAll(llmClient.generateQuizCommands(quizSource(content), ""));
                job.fileSucceeded(file.getFileId());
            } catch (Exception e) {
                log.error("파일 퀴즈 생성 실패: job={}, file={}", jobId, file.getFileId(), e);
                job.fileFailed(file.getFileId(),
                        e.getMessage() != null ? e.getMessage() : "퀴즈 생성에 실패했습니다.");
            }
            jobRepository.save(job);
        }

        if (!job.hasAnySucceededFile()) {
            job.fail(overallFailureMessage(job));
            jobRepository.save(job);
            analytics.quizGenerationFailed(job.getMemberId(), "no_content");
            return;
        }

        try {
            // 생성된 전 문항이 유효한 객관식 보기를 가져야 한다(정책) — 하나라도 불량이면 폴더 생성 실패로 처리(재시도).
            requireValidChoices(commands);
            List<QuizFolderSource> sources = job.succeededFileIds().stream()
                    .map(fileId -> new QuizFolderSource(fileId, SourceType.FILE))
                    .toList();
            QuizFolder folder = QuizFolder.create(job.getMemberId(), job.getFolderName(),
                    sources, commands).folder();
            folderRepository.save(folder);
            reviewCardService.initializeCards(
                    folder.getQuizzes().stream().map(Quiz::getId).toList(), Instant.now());
            job.succeed(folder.getId());
            double durationSeconds = (System.nanoTime() - startNanos) / 1_000_000_000.0;
            analytics.quizGenerationCompleted(job.getMemberId(), folder.getQuizzes().size(),
                    durationSeconds, anyNotion ? "notion" : "file");
        } catch (Exception e) {
            log.error("퀴즈 폴더 생성 실패: {}", jobId, e);
            job.fail(e.getMessage() != null ? e.getMessage() : "퀴즈 생성에 실패했습니다.");
            analytics.quizGenerationFailed(job.getMemberId(), generationFailureReason(e));
        }
        jobRepository.save(job);
    }

    // 폴더 생성 단계 실패를 PostHog reason 값으로 축약한다 (DEV-278).
    private static String generationFailureReason(Exception e) {
        if (e instanceof InvalidQuizChoicesException) {
            return "invalid_choices";
        }
        return "generation_error";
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
