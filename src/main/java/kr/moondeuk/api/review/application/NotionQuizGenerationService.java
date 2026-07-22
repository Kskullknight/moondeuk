package kr.moondeuk.api.review.application;

import kr.moondeuk.api.connection.domain.NotionConnection;
import kr.moondeuk.api.connection.domain.NotionPage;
import kr.moondeuk.api.connection.domain.repository.NotionConnectionRepository;
import kr.moondeuk.api.connection.domain.repository.NotionPageRepository;
import kr.moondeuk.api.connection.exception.ConnectionNotFoundException;
import kr.moondeuk.api.connection.exception.NotionPageNotFoundException;
import kr.moondeuk.api.connection.exception.NotionUnauthorizedException;
import kr.moondeuk.api.connection.infrastructure.notion.NotionApiClient;
import kr.moondeuk.api.review.domain.QuizCommand;
import kr.moondeuk.api.review.domain.QuizFolder;
import kr.moondeuk.api.review.domain.QuizGenerationJob;
import kr.moondeuk.api.review.domain.SourceType;
import kr.moondeuk.api.review.repository.QuizFolderRepository;
import kr.moondeuk.api.review.repository.QuizGenerationJobRepository;
import kr.moondeuk.api.review.infrastructure.S3.S3ContentWriter;
import kr.moondeuk.api.review.infrastructure.ai.LlmClient;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.UUID;

// 페이지 1개 → 폴더 1개 파이프라인. 단계별 잡 저장은 각각 짧은 트랜잭션 —
// 내부에 노션·S3·LLM 장시간 호출이 있으므로 전체를 한 트랜잭션으로 묶지 않는다.
@Slf4j
@Service
public class NotionQuizGenerationService {

    private final QuizGenerationJobRepository jobRepository;
    private final QuizFolderRepository folderRepository;
    private final NotionConnectionRepository connectionRepository;
    private final NotionPageRepository pageRepository;
    private final NotionApiClient notionApiClient;
    private final S3ContentWriter s3ContentWriter;
    private final LlmClient llmClient;

    public NotionQuizGenerationService(QuizGenerationJobRepository jobRepository,
                                       QuizFolderRepository folderRepository,
                                       NotionConnectionRepository connectionRepository,
                                       NotionPageRepository pageRepository,
                                       NotionApiClient notionApiClient,
                                       S3ContentWriter s3ContentWriter,
                                       @Qualifier("sdkBedrockLlmClient") LlmClient llmClient) {
        this.jobRepository = jobRepository;
        this.folderRepository = folderRepository;
        this.connectionRepository = connectionRepository;
        this.pageRepository = pageRepository;
        this.notionApiClient = notionApiClient;
        this.s3ContentWriter = s3ContentWriter;
        this.llmClient = llmClient;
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

        NotionConnection connection = null;
        try {
            connection = connectionRepository.findById(job.getConnectionId())
                    .orElseThrow(() -> new ConnectionNotFoundException(job.getConnectionId()));
            NotionPage page = pageRepository
                    .findByConnectionIdAndNotionPageId(job.getConnectionId(), job.getSourceReference())
                    .orElseThrow(() -> new NotionPageNotFoundException(job.getSourceReference()));

            String markdown = notionApiClient.fetchPageMarkdown(
                    connection.getAccessToken(), job.getSourceReference());
            progress(job, 30);

            String key = "notion/" + job.getMemberId() + "/" + UUID.randomUUID() + ".md";
            String documentUrl = s3ContentWriter.upload(key, markdown, "text/markdown");
            progress(job, 50);

            List<QuizCommand> commands = llmClient.generateQuizCommands(documentUrl, "");
            progress(job, 80);

            QuizFolder folder = QuizFolder.create(job.getMemberId(), SourceType.NOTION,
                    job.getSourceReference(), page.getTitle(), commands).folder();
            folderRepository.save(folder);

            job.succeed(folder.getId());
            jobRepository.save(job);
        } catch (NotionUnauthorizedException e) {
            log.warn("노션 401 — 커넥션을 REVOKED로 전환하고 잡을 실패 처리합니다: {}", jobId);
            if (connection != null) {
                connection.revoke();
                connectionRepository.save(connection);
            }
            fail(job, "노션 연결이 해제되었습니다.");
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
