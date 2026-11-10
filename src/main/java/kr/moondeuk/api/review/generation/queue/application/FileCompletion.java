package kr.moondeuk.api.review.generation.queue.application;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import kr.moondeuk.api.content.domain.Content;
import kr.moondeuk.api.content.repository.ContentRepository;
import kr.moondeuk.api.review.generation.domain.QuizGenerationFailureCode;
import kr.moondeuk.api.review.generation.domain.QuizGenerationJob;
import kr.moondeuk.api.review.generation.domain.staged.ChunkOutcome;
import kr.moondeuk.api.review.generation.domain.staged.ChunkOutcome.ChunkStatus;
import kr.moondeuk.api.review.generation.domain.staged.ChunkOutcome.GeneratedQuiz;
import kr.moondeuk.api.review.generation.domain.staged.VocabQuizAssembler;
import kr.moondeuk.api.review.generation.queue.domain.GenerationChunk;
import kr.moondeuk.api.review.generation.queue.domain.GenerationChunking;
import kr.moondeuk.api.review.generation.queue.repository.GenerationChunkRepository;
import kr.moondeuk.api.review.generation.queue.repository.GenerationChunkingRepository;
import kr.moondeuk.api.review.generation.queue.repository.QueueJobRepository;
import kr.moondeuk.api.review.generation.repository.QuizGenerationJobRepository;
import kr.moondeuk.api.review.quiz.domain.Quiz;
import kr.moondeuk.api.review.quiz.domain.QuizCommand;
import kr.moondeuk.api.review.quiz.domain.QuizFolder;
import kr.moondeuk.api.review.quiz.domain.SourceType;
import kr.moondeuk.api.review.quiz.repository.GeneratingFolderRepository;
import kr.moondeuk.api.review.reviewcard.application.ReviewCardService;
import kr.moondeuk.api.review.topic.domain.Concept;
import kr.moondeuk.api.review.topic.domain.ConceptRepository;
import kr.moondeuk.api.review.topic.domain.KnowledgeType;
import lombok.extern.slf4j.Slf4j;

// 큐 경로 파일 종결(DEV-694).
// - fail: 준비(⓪)·청킹(②)이 영구 오류로 끝났을 때 — 파일 청킹 행과 잡 파일 행을 한 트랜잭션에서 한 번만 실패로 바꾼다.
// - complete: 모든 청크가 끝난 파일(ALL_CHUNKS_DONE)을 마무리한다. FINALIZING 선점의 승자만, 한 트랜잭션에서:
//     단어장(VOCAB) 청크는 파일 전체에서 단어를 골라(VocabQuizAssembler, 파일당 100개) 개념·문항·카드를 만들어 공개하고,
//     공개 문항 수(같은 트랜잭션 INSERT 포함)로 성공(FINALIZED·잡 파일 SUCCEEDED) 또는 실패(전부 건너뜀 = 개념 추출 실패,
//     그 외 문항 0 = 생성 실패)를 정한다. 선점 뒤 이 트랜잭션 전에 죽으면 정체 감시가 FINALIZING 을 되돌려 다시 부른다.
// 둘 다 끝에 잡 마무리를 부른다(마지막 파일이면 잡이 종결된다, 멱등).
@Slf4j
@Component
public class FileCompletion {

    private final GenerationChunkingRepository chunkings;
    private final GenerationChunkRepository chunks;
    private final QueueJobRepository queueJobs;
    private final QuizGenerationJobRepository jobRepository;
    private final ContentRepository contents;
    private final GeneratingFolderRepository generatingFolders;
    private final ConceptRepository concepts;
    private final ReviewCardService reviewCardService;
    private final JobCompletion jobCompletion;
    private final TransactionTemplate transaction;
    private final QueueMetrics metrics;

    public FileCompletion(GenerationChunkingRepository chunkings, GenerationChunkRepository chunks,
                          QueueJobRepository queueJobs, QuizGenerationJobRepository jobRepository,
                          ContentRepository contents, GeneratingFolderRepository generatingFolders,
                          ConceptRepository concepts, ReviewCardService reviewCardService, JobCompletion jobCompletion,
                          PlatformTransactionManager transactionManager, QueueMetrics metrics) {
        this.chunkings = chunkings;
        this.chunks = chunks;
        this.queueJobs = queueJobs;
        this.jobRepository = jobRepository;
        this.contents = contents;
        this.generatingFolders = generatingFolders;
        this.concepts = concepts;
        this.reviewCardService = reviewCardService;
        this.jobCompletion = jobCompletion;
        this.transaction = new TransactionTemplate(transactionManager);
        this.metrics = metrics;
    }

    public void fail(String jobId, String fileId, QuizGenerationFailureCode code, String message) {
        Boolean failed = transaction.execute(status -> chunkings.find(jobId, fileId)
                .filter(chunking -> chunkings.markFailed(chunking.id(), code.name(), message))
                .map(chunking -> queueJobs.markFileFailed(jobId, fileId, code, message))
                .orElse(false));
        if (Boolean.TRUE.equals(failed)) {
            metrics.unitFailed("file");
            log.warn("큐 생성 파일 실패 [job={}, file={}, code={}, message={}]", jobId, fileId, code, message);
        }
        jobCompletion.complete(jobId);
    }

    public void complete(String jobId, String fileId) {
        GenerationChunking chunking = chunkings.find(jobId, fileId).orElse(null);
        if (chunking == null) {
            return;
        }
        Boolean claimed = transaction.execute(status -> chunkings.claimFinalizing(chunking.id()));
        if (Boolean.TRUE.equals(claimed)) {
            String folderId = jobRepository.findById(jobId).map(QuizGenerationJob::getFolderId).orElse(null);
            transaction.executeWithoutResult(status -> finalizeFile(chunking, folderId));
        }
        if (Boolean.TRUE.equals(claimed) || chunking.status().terminal()) {
            jobCompletion.complete(jobId);
        }
    }

    private void finalizeFile(GenerationChunking chunking, String folderId) {
        List<GenerationChunk> all = chunks.findAllByFile(chunking.jobId(), chunking.fileId());
        List<GenerationChunk> vocab = all.stream()
                .filter(chunk -> chunk.status() == GenerationChunk.Status.COMPLETED)
                .filter(chunk -> GenerationChunk.VOCAB.equals(chunk.knowledgeType()))
                .toList();
        if (!vocab.isEmpty() && folderId != null) {
            publishVocab(chunking.fileId(), folderId, vocab);
        }
        int quizzes = folderId == null ? 0 : queueJobs.countQuizzes(folderId, chunking.fileId());
        if (quizzes > 0) {
            chunkings.markFinalized(chunking.id());
            queueJobs.markFileSucceeded(chunking.jobId(), chunking.fileId());
            log.info("큐 생성 파일 완료 [job={}, file={}, chunks={}, quizzes={}]", chunking.jobId(), chunking.fileId(),
                    all.size(), quizzes);
            return;
        }
        boolean allSkipped = !all.isEmpty() && all.stream().allMatch(c -> c.status() == GenerationChunk.Status.SKIPPED);
        QuizGenerationFailureCode code = allSkipped ? QuizGenerationFailureCode.CONCEPT_EXTRACTION_EMPTY
                : QuizGenerationFailureCode.AI_ERROR;
        String message = allSkipped ? "자료에서 문제로 만들 개념을 찾지 못했습니다." : "유효한 퀴즈를 만들지 못했습니다.";
        chunkings.markFailed(chunking.id(), code.name(), message);
        queueJobs.markFileFailed(chunking.jobId(), chunking.fileId(), code, message);
        metrics.unitFailed("file");
        log.warn("큐 생성 파일 실패 [job={}, file={}, code={}]", chunking.jobId(), chunking.fileId(), code);
    }

    // 단어장 청크 — 파일 전체 단어에서 고른 문항을 청크(주제)별로 개념과 함께 공개한다(주제 행은 개념 워커가 이미 만들었다)
    private void publishVocab(String fileId, String folderId, List<GenerationChunk> vocabChunks) {
        List<ChunkOutcome> outcomes = vocabChunks.stream()
                .map(chunk -> new ChunkOutcome(chunk.seq(), ChunkStatus.COMPLETED, null, null, chunk.title(),
                        chunk.learningGoal(), List.of(), List.of(), 0, List.of(), List.of(), 0L, KnowledgeType.VOCAB,
                        chunk.routeReason(), QueueJson.vocab(chunk.vocabJson())))
                .toList();
        List<ChunkOutcome> assembled = VocabQuizAssembler.apply(outcomes, Set.of(), VocabQuizAssembler.seedOf(fileId));
        Source source = sourceOf(fileId);
        Instant now = Instant.now();
        List<Concept> conceptRows = new ArrayList<>();
        List<Quiz> quizzes = new ArrayList<>();
        for (int i = 0; i < vocabChunks.size(); i++) {
            String topicId = vocabChunks.get(i).id();
            ChunkOutcome outcome = assembled.get(i);
            Map<Integer, String> conceptIds = new HashMap<>();
            for (ChunkOutcome.Concept concept : outcome.concepts()) {
                String conceptId = UUID.randomUUID().toString();
                conceptIds.put(concept.index(), conceptId);
                conceptRows.add(Concept.createWithId(conceptId, topicId, concept.name(), concept.definition(), now));
            }
            for (GeneratedQuiz quiz : outcome.kept()) {
                QuizCommand command = new QuizCommand(quiz.question(), quiz.answer(), quiz.choices())
                        .withReportMeta(topicId, conceptIds.get(quiz.conceptIndex()), quiz.evidence(), quiz.pages())
                        .withSource(fileId, source.name(), source.type());
                if (command.isValid() && command.hasValidChoices()) {
                    quizzes.add(QuizFolder.draftToQuiz(command, folderId, now));
                }
            }
        }
        concepts.saveAll(conceptRows);
        generatingFolders.appendQuizzes(folderId, quizzes);
        reviewCardService.initializeCards(quizzes.stream().map(Quiz::getId).toList(), now);
    }

    private Source sourceOf(String fileId) {
        Content content = contents.findById(fileId).orElse(null);
        if (content == null) {
            return new Source(null, SourceType.FILE);
        }
        return new Source(content.getName(), content.isFromNotion() ? SourceType.NOTION : SourceType.FILE);
    }

    record Source(String name, SourceType type) {
    }

    public static String messageOf(Throwable failure) {
        return failure.getMessage() != null ? failure.getMessage() : "퀴즈 생성에 실패했습니다.";
    }
}
