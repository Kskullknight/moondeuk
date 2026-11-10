package kr.moondeuk.api.review.generation.queue.application;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.UUID;

import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import kr.moondeuk.api.content.domain.Content;
import kr.moondeuk.api.content.repository.ContentRepository;
import kr.moondeuk.api.review.generation.domain.QuizGenerationJob;
import kr.moondeuk.api.review.generation.domain.QuizGenerationStatus;
import kr.moondeuk.api.review.generation.queue.domain.GenerationChunking;
import kr.moondeuk.api.review.generation.queue.repository.GenerationChunkingRepository;
import kr.moondeuk.api.review.generation.repository.QuizGenerationJobRepository;
import kr.moondeuk.api.review.quiz.domain.QuizFolder;
import kr.moondeuk.api.review.quiz.domain.QuizFolderSource;
import kr.moondeuk.api.review.quiz.domain.SourceType;
import kr.moondeuk.api.review.quiz.repository.QuizFolderRepository;
import kr.moondeuk.api.shared.infrastructure.queue.TaskQueue;
import lombok.extern.slf4j.Slf4j;

// 큐 경로 잡 시작(DEV-694) — ReviewService 가 과금·잡 저장을 끝낸 PENDING 잡을 넘긴다. 한 트랜잭션에서
//   1) 문항 없는 생성 중 폴더를 만들고(앱이 잡 응답의 folderId 로 바로 연다) 소스는 파일 전부(노션 유래면 NOTION),
//   2) 잡을 RUNNING·QUEUE 로 돌려 폴더를 붙이고,
//   3) 파일마다 청킹 행(PREPARING)을 둔다.
// 커밋 뒤 파일마다 prepare-file 을 낸다. 발행 실패는 삼킨다 — 정체 감시가 PREPARING 으로 남은 파일에 다시 낸다.
// PENDING 이 아닌 잡은 이미 시작했으므로 아무것도 하지 않는다. 같은 파일이 두 번 들어와도 한 번만 처리한다.
@Slf4j
@Component
public class QueueJobLauncher {

    private final QuizGenerationJobRepository jobRepository;
    private final ContentRepository contentRepository;
    private final QuizFolderRepository folderRepository;
    private final GenerationChunkingRepository chunkings;
    private final TaskQueue taskQueue;
    private final TransactionTemplate transaction;

    public QueueJobLauncher(QuizGenerationJobRepository jobRepository, ContentRepository contentRepository,
                            QuizFolderRepository folderRepository, GenerationChunkingRepository chunkings,
                            TaskQueue taskQueue, PlatformTransactionManager transactionManager) {
        this.jobRepository = jobRepository;
        this.contentRepository = contentRepository;
        this.folderRepository = folderRepository;
        this.chunkings = chunkings;
        this.taskQueue = taskQueue;
        this.transaction = new TransactionTemplate(transactionManager);
    }

    public void start(String jobId) {
        List<String> fileIds = transaction.execute(status -> begin(jobId));
        if (fileIds == null) {
            return;
        }
        for (String fileId : fileIds) {
            try {
                taskQueue.publish(GenerationQueues.PREPARE_FILE, QueueMessage.ofFile(jobId, fileId).toJson());
            } catch (RuntimeException e) {
                log.error("파일 준비 메시지 발행 실패 — 정체 감시가 다시 낸다 [job={}, file={}]", jobId, fileId, e);
            }
        }
    }

    private List<String> begin(String jobId) {
        QuizGenerationJob job = jobRepository.findById(jobId).orElse(null);
        if (job == null || job.getStatus() != QuizGenerationStatus.PENDING) {
            return List.of();
        }
        List<String> fileIds = List.copyOf(new LinkedHashSet<>(job.getFiles().stream()
                .map(QuizGenerationJob.JobFile::getFileId).toList()));
        List<QuizFolderSource> sources = fileIds.stream().map(this::sourceOf).toList();
        QuizFolder folder = QuizFolder.createEmpty(job.getMemberId(), job.getFolderName(), sources, jobId);
        folderRepository.save(folder);
        job.useQueuePipeline();
        job.run();
        job.attachFolder(folder.getId());
        jobRepository.save(job);
        for (String fileId : fileIds) {
            chunkings.insert(GenerationChunking.preparing(UUID.randomUUID().toString(), jobId, fileId));
        }
        log.info("큐 생성 잡 시작 [job={}, folder={}, files={}]", jobId, folder.getId(), fileIds.size());
        return fileIds;
    }

    private QuizFolderSource sourceOf(String fileId) {
        boolean notion = contentRepository.findById(fileId).map(Content::isFromNotion).orElse(false);
        return new QuizFolderSource(fileId, notion ? SourceType.NOTION : SourceType.FILE);
    }
}
