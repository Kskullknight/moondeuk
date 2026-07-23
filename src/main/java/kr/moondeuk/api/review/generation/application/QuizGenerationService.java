package kr.moondeuk.api.review.generation.application;

import kr.moondeuk.api.review.reviewcard.application.ReviewCardService;

import kr.moondeuk.api.content.domain.Content;
import kr.moondeuk.api.review.generation.exception.ContentNotFoundException;
import kr.moondeuk.api.content.repository.ContentRepository;
import kr.moondeuk.api.review.quiz.domain.Quiz;
import kr.moondeuk.api.review.quiz.domain.QuizCommand;
import kr.moondeuk.api.review.quiz.domain.QuizFolder;
import kr.moondeuk.api.review.generation.domain.QuizGenerationJob;
import kr.moondeuk.api.review.quiz.repository.QuizFolderRepository;
import kr.moondeuk.api.review.generation.repository.QuizGenerationJobRepository;
import kr.moondeuk.api.review.generation.infrastructure.ai.LlmClient;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.List;

// 파일(콘텐츠) 1개 → 폴더 1개 파이프라인. review는 이미 S3에 저장된 file을 읽어 문제만 생성한다.
// 단계별 잡 저장은 각각 짧은 트랜잭션 — 내부 LLM 장시간 호출이 있으므로 전체를 한 트랜잭션으로 묶지 않는다.
@Slf4j
@Service
public class QuizGenerationService {

    private final QuizGenerationJobRepository jobRepository;
    private final QuizFolderRepository folderRepository;
    private final ContentRepository contentRepository;
    private final LlmClient llmClient;
    private final ReviewCardService reviewCardService;

    public QuizGenerationService(QuizGenerationJobRepository jobRepository,
                                 QuizFolderRepository folderRepository,
                                 ContentRepository contentRepository,
                                 @Qualifier("sdkBedrockLlmClient") LlmClient llmClient,
                                 ReviewCardService reviewCardService) {
        this.jobRepository = jobRepository;
        this.folderRepository = folderRepository;
        this.contentRepository = contentRepository;
        this.llmClient = llmClient;
        this.reviewCardService = reviewCardService;
    }

    @Async
    public void generateAsync(String jobId) {
        QuizGenerationJob job = jobRepository.findById(jobId).orElse(null);
        if (job == null) {
            log.warn("생성 대상 잡이 사라졌습니다: {}", jobId);
            return;
        }
        job.run();
        jobRepository.save(job);

        try {
            Content content = contentRepository.findById(job.getSourceReference())
                    .orElseThrow(() -> new ContentNotFoundException(job.getSourceReference()));
            progress(job, 30);

            List<QuizCommand> commands = llmClient.generateQuizCommands(content.getUrl(), "");
            progress(job, 80);

            QuizFolder folder = QuizFolder.create(job.getMemberId(), job.getSourceType(),
                    job.getSourceReference(), content.getName(), commands).folder();
            folderRepository.save(folder);

            // 피처 1: 생성된 각 퀴즈에 복습 카드를 붙인다(생성 즉시 due).
            reviewCardService.initializeCards(
                    folder.getQuizzes().stream().map(Quiz::getId).toList(), Instant.now());

            job.succeed(folder.getId());
            jobRepository.save(job);
        } catch (Exception e) {
            log.error("퀴즈 생성 잡이 실패했습니다: {}", jobId, e);
            fail(job, e.getMessage() != null ? e.getMessage() : "퀴즈 생성에 실패했습니다.");
        }
    }

    private void progress(QuizGenerationJob job, int progress) {
        job.updateProgress(progress);
        jobRepository.save(job);
    }

    private void fail(QuizGenerationJob job, String message) {
        job.fail(message);
        jobRepository.save(job);
    }
}
