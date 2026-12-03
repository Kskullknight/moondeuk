package kr.moondeuk.api.review.generation.queue.application;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import io.micrometer.core.instrument.MeterRegistry;
import kr.moondeuk.api.content.domain.Content;
import kr.moondeuk.api.content.repository.ContentRepository;
import kr.moondeuk.api.review.generation.application.staged.StagedChunkRunner;
import kr.moondeuk.api.review.generation.application.staged.StagedSettings;
import kr.moondeuk.api.review.generation.domain.QuizGenerationJob;
import kr.moondeuk.api.review.generation.domain.staged.ChunkOutcome.GeneratedQuiz;
import kr.moondeuk.api.review.generation.queue.domain.GenerationBatch;
import kr.moondeuk.api.review.generation.queue.domain.GenerationChunk;
import kr.moondeuk.api.review.generation.queue.repository.GenerationBatchRepository;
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
import kr.moondeuk.api.shared.infrastructure.queue.QueueProperties;
import kr.moondeuk.api.shared.infrastructure.queue.TaskEnvelope;
import kr.moondeuk.api.review.generation.queue.repository.FairReleaseRepository.Stage;
import lombok.extern.slf4j.Slf4j;

// ⑤ 필터·공개 워커(DEV-694, filter) — 사용자가 첫 문항을 받는 단계. GENERATED 묶음 하나를 청크 러너와 같은 규칙으로 필터하고
// (빈 개념 다시 채우기 1회, 개념당 유지 상한) 유지 문항을 그 자리에서 폴더에 공개한다. 한 트랜잭션에서:
//   묶음 GENERATED → DONE(판정·유지 수) · 문항 행 추가(애그리거트 save 아님) · 복습 카드 · 청크/파일 카운터.
// 묶음 DONE 이 조건부라 재전달되면 0행을 보고 아무것도 다시 붙이지 않는다(카드 재초기화로 FSRS 가 리셋되지 않는다).
// 보기가 불량한 문항은 문항 단위로 버린다 — 원인이 생성 결과라 재시도해도 같고, 이미 공개한 문항을 되돌릴 수 없으므로 묶음·잡을 실패시키지 않는다.
// 일시 오류는 던지고, 영구·마지막 수신이면 묶음 FAILED.
// 파일이 이미 실패했으면(DEV-705) 문항을 공개하지 않는다 — LLM 전엔 묶음 실패로, 공개 트랜잭션 안에서 파일 행을 잠가 다시 보고 그새
// 실패했으면 묶음은 DONE(0건)으로 끝내되 문항·카드를 붙이지 않는다. 잡 성공 시 실패한 파일은 removeSources + 환불되므로 문항이 남으면 안 된다.
@Slf4j
@Component
public class FilterWorker {

    private final GenerationBatchRepository batches;
    private final GenerationChunkRepository chunks;
    private final GenerationChunkingRepository chunkings;
    private final QuizGenerationJobRepository jobRepository;
    private final ContentRepository contents;
    private final GeneratingFolderRepository generatingFolders;
    private final ReviewCardService reviewCardService;
    private final StagedChunkRunner runner;
    private final StagedSettings settings;
    private final ChunkCompletion chunkCompletion;
    private final FileCompletion fileCompletion;
    private final FairReleaser releaser;
    private final int maxReceive;
    private final TransactionTemplate transaction;
    private final MeterRegistry meterRegistry;
    private final QueueJobRepository queueJobs;
    private final QueueMetrics metrics;

    public FilterWorker(GenerationBatchRepository batches, GenerationChunkRepository chunks,
                        GenerationChunkingRepository chunkings,
                        QuizGenerationJobRepository jobRepository, ContentRepository contents,
                        GeneratingFolderRepository generatingFolders, ReviewCardService reviewCardService,
                        StagedChunkRunner runner, StagedSettings settings, ChunkCompletion chunkCompletion,
                        FileCompletion fileCompletion, FairReleaser releaser, QueueProperties properties,
                        PlatformTransactionManager transactionManager, MeterRegistry meterRegistry,
                        QueueJobRepository queueJobs, QueueMetrics metrics) {
        this.batches = batches;
        this.chunks = chunks;
        this.chunkings = chunkings;
        this.jobRepository = jobRepository;
        this.contents = contents;
        this.generatingFolders = generatingFolders;
        this.reviewCardService = reviewCardService;
        this.runner = runner;
        this.settings = settings;
        this.chunkCompletion = chunkCompletion;
        this.fileCompletion = fileCompletion;
        this.releaser = releaser;
        this.maxReceive = properties.spec(GenerationQueues.FILTER).maxReceive();
        this.transaction = new TransactionTemplate(transactionManager);
        this.meterRegistry = meterRegistry;
        this.queueJobs = queueJobs;
        this.metrics = metrics;
    }

    public void handle(TaskEnvelope envelope) {
        QueueWorkerContext.run(envelope, message -> {
            GenerationBatch batch = batches.findById(message.unitId()).orElse(null);
            if (batch == null) {
                log.warn("필터할 묶음 행이 없음 — 무시");
                return;
            }
            if (batch.status() == GenerationBatch.Status.GENERATED) {
                // 묶음을 꺼냈다 — 같은 퀴즈 생성 작업의 다음 묶음을 필터 큐에 세운다
                releaser.started(Stage.FILTER, batch.id(), batch.jobId());
                filter(envelope, batch);
            } else if (batch.status() == GenerationBatch.Status.PENDING) {
                // 아직 생성 전인 묶음의 필터 메시지 — 생성 큐 발행이 유실됐을 수 있다
                releaser.resend(Stage.GENERATE, batch.jobId());
            }
        });
    }

    private void filter(TaskEnvelope envelope, GenerationBatch batch) {
        GenerationChunk chunk = chunks.findById(batch.chunkId())
                .orElseThrow(() -> new IllegalStateException("묶음의 청크가 없음: " + batch.chunkId()));
        // 잡이 진행 중이 아니거나 파일이 이미 끝났으면 필터 LLM 을 부르기 전에 재전달 없이 묶음 실패(DEV-697·DEV-705)
        Optional<QuizGenerationJob> found = jobRepository.findById(batch.jobId());
        String stop = QueueJobGuard.stopReason(found, batch.jobId(), chunkings.find(batch.jobId(), batch.fileId()),
                batch.fileId());
        if (stop != null) {
            log.warn("묶음 필터 중단 — {} [chunk={}, batch={}]", stop, chunk.seq(), batch.batchIndex());
            GenerateWorker.failBatch(batch, stop, chunkCompletion, fileCompletion, batches, transaction, metrics);
            return;
        }
        QuizGenerationJob job = found.get();
        Integer keepPerConcept = settings.options().keepPerConcept();
        StagedChunkRunner.FilteredBatch filtered;
        try {
            StagedTrack track = StagedTrack.ofStored(settings, chunk.knowledgeType());
            filtered = runner.filterBatch(chunk.text(), QueueJson.sentences(chunk.sentencesJson()),
                    GenerateWorker.localConcepts(batch), QueueJson.quizzes(batch.generatedJson()), track.prompts(),
                    settings.models(), settings.options().quizzesPerConcept(), keepPerConcept,
                    track.excludedFilterRules(), track.filterRuleOverrides(), chunk.seq());
        } catch (RuntimeException e) {
            if (!QueueFailures.isPermanent(e, envelope, maxReceive)) {
                throw QueueFailures.retryLater(e);
            }
            // 영구 실패 ERROR 는 QueueFailures 가 남긴다
            GenerateWorker.failBatch(batch, FileCompletion.messageOf(e), chunkCompletion, fileCompletion, batches,
                    transaction, metrics);
            return;
        }
        List<GeneratedQuiz> kept = StagedChunkRunner.keptQuizzes(filtered.quizzes(), filtered.verdicts(), keepPerConcept);
        List<Quiz> quizzes = toQuizzes(batch, chunk, kept);
        Instant now = Instant.now();
        String folderId = job.getFolderId();
        Published published = transaction.execute(status -> {
            if (!batches.markDone(batch.id(), QueueJson.write(filtered.verdicts()), quizzes.size())) {
                return null;
            }
            // 필터 LLM 이 도는 사이 파일이 실패로 끝났으면 공개하지 않는다(DEV-705) — 파일 행을 잠가 파일 실패 전이와 직렬화한다
            // (이 트랜잭션이 끝에 같은 행의 카운터를 갱신하므로 잠금이 더 늘지 않고, 묶음 → 파일 순서는 failBatch 와 같다).
            // 묶음은 DONE(유지 수 기록)으로 끝내 청크·파일 카운터는 그대로 흐른다
            boolean fileOpen = chunkings.lock(batch.jobId(), batch.fileId())
                    .map(chunking -> !chunking.status().terminal()).orElse(false);
            boolean first = false;
            if (fileOpen) {
                generatingFolders.appendQuizzes(folderId, quizzes);
                reviewCardService.initializeCards(quizzes.stream().map(Quiz::getId).toList(), now);
                first = !quizzes.isEmpty() && queueJobs.markFirstQuiz(batch.jobId(), now);
            }
            return new Published(chunkCompletion.batchFinished(batch.chunkId(), batch.jobId(), batch.fileId(), false),
                    first, fileOpen);
        });
        if (published == null) {
            return;
        }
        if (!published.fileOpen()) {
            log.warn("묶음 필터 뒤 파일이 이미 끝나 문항을 공개하지 않음 [chunk={}, batch={}, kept={}]", chunk.seq(),
                    batch.batchIndex(), quizzes.size());
        } else {
            if (published.first()) {
                // created_at 은 초 단위 컬럼이라 반올림으로 now 보다 늦을 수 있다 — 음수는 타이머가 버리므로 0 으로
                Duration elapsed = Duration.between(job.getCreatedAt(), now);
                elapsed = elapsed.isNegative() ? Duration.ZERO : elapsed;
                metrics.firstQuiz(elapsed);
                log.info("첫 문항 공개 [job={}, elapsed={}s]", batch.jobId(), elapsed.toSeconds());
            }
            meterRegistry.counter("quiz.generation.queue.published").increment(quizzes.size());
            log.info("묶음 공개 [chunk={}, batch={}, generated={}, published={}]", chunk.seq(), batch.batchIndex(),
                    filtered.quizzes().size(), quizzes.size());
        }
        if (published.allDone()) {
            fileCompletion.complete(batch.jobId(), batch.fileId());
        }
    }

    // 공개 트랜잭션 결과 — 청크·파일이 다 끝났는지, 잡의 첫 문항이었는지, 파일이 열려 있어 실제로 공개했는지
    private record Published(boolean allDone, boolean first, boolean fileOpen) {
    }

    // 유지 문항 → 공개 문항. 문항의 개념 번호(묶음 안 1..k)를 묶음 개념의 ID 로, 주제는 청크 ID, 출처는 파일. 불량 문항은 버린다
    private List<Quiz> toQuizzes(GenerationBatch batch, GenerationChunk chunk, List<GeneratedQuiz> kept) {
        List<QueueJson.BatchConcept> concepts = QueueJson.concepts(batch.conceptsJson());
        Content content = contents.findById(batch.fileId()).orElse(null);
        String sourceName = content == null ? null : content.getName();
        SourceType sourceType = content != null && content.isFromNotion() ? SourceType.NOTION : SourceType.FILE;
        Instant now = Instant.now();
        List<Quiz> quizzes = new ArrayList<>(kept.size());
        int invalid = 0;
        for (GeneratedQuiz quiz : kept) {
            Integer local = quiz.conceptIndex();
            String conceptId = local == null || local < 1 || local > concepts.size() ? null
                    : concepts.get(local - 1).conceptId();
            QuizCommand command = new QuizCommand(quiz.question(), quiz.answer(), quiz.choices())
                    .withReportMeta(chunk.id(), conceptId, quiz.evidence(), quiz.pages())
                    .withSource(batch.fileId(), sourceName, sourceType);
            if (command.isValid() && command.hasValidChoices()) {
                quizzes.add(QuizFolder.draftToQuiz(command, null, now));
            } else {
                invalid++;
            }
        }
        if (invalid > 0) {
            meterRegistry.counter("quiz.generation.invalid_choices").increment(invalid);
            log.warn("불량 보기 문항 제외 [chunk={}, batch={}, dropped={}]", chunk.seq(), batch.batchIndex(), invalid);
        }
        return quizzes;
    }
}
