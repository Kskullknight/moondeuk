package kr.moondeuk.api.review.generation.queue.application;

import java.util.ArrayList;
import java.util.List;

import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import kr.moondeuk.api.review.generation.application.staged.StagedChunkRunner;
import kr.moondeuk.api.review.generation.application.staged.StagedSettings;
import kr.moondeuk.api.review.generation.domain.staged.ChunkOutcome.Concept;
import kr.moondeuk.api.review.generation.queue.domain.GenerationBatch;
import kr.moondeuk.api.review.generation.queue.domain.GenerationChunk;
import kr.moondeuk.api.review.generation.queue.repository.GenerationBatchRepository;
import kr.moondeuk.api.review.generation.queue.repository.GenerationChunkRepository;
import kr.moondeuk.api.review.generation.queue.repository.GenerationChunkingRepository;
import kr.moondeuk.api.review.generation.repository.QuizGenerationJobRepository;
import kr.moondeuk.api.shared.infrastructure.queue.QueueProperties;
import kr.moondeuk.api.shared.infrastructure.queue.TaskEnvelope;
import kr.moondeuk.api.review.generation.queue.repository.FairReleaseRepository.Stage;
import lombok.extern.slf4j.Slf4j;

// ④ 생성 워커(DEV-694, generate). PENDING 묶음 하나의 개념(묶음 안 번호 1..k 로 다시 매겨)으로 청크 러너와 같은 규칙의 문항을 만들고
// (근거 위치 포함) GENERATED 로 결과를 남긴 뒤 커밋 뒤 filter 를 낸다. 결과를 행에 두므로 재전달돼도 다시 생성하지 않는다 —
// 이미 GENERATED 면 filter 만 다시 낸다. 일시 오류는 던지고, 영구·마지막 수신이면 묶음 FAILED 로 청크 카운터를 올린다.
@Slf4j
@Component
public class GenerateWorker {

    private final GenerationBatchRepository batches;
    private final GenerationChunkRepository chunks;
    private final GenerationChunkingRepository chunkings;
    private final QuizGenerationJobRepository jobRepository;
    private final StagedChunkRunner runner;
    private final StagedSettings settings;
    private final ChunkCompletion chunkCompletion;
    private final FileCompletion fileCompletion;
    private final FairReleaser releaser;
    private final int maxReceive;
    private final TransactionTemplate transaction;
    private final QueueMetrics metrics;

    public GenerateWorker(GenerationBatchRepository batches, GenerationChunkRepository chunks,
                          GenerationChunkingRepository chunkings,
                          QuizGenerationJobRepository jobRepository, StagedChunkRunner runner,
                          StagedSettings settings, ChunkCompletion chunkCompletion, FileCompletion fileCompletion,
                          FairReleaser releaser, QueueProperties properties, PlatformTransactionManager transactionManager,
                          QueueMetrics metrics) {
        this.batches = batches;
        this.chunks = chunks;
        this.chunkings = chunkings;
        this.jobRepository = jobRepository;
        this.runner = runner;
        this.settings = settings;
        this.chunkCompletion = chunkCompletion;
        this.fileCompletion = fileCompletion;
        this.releaser = releaser;
        this.maxReceive = properties.spec(GenerationQueues.GENERATE).maxReceive();
        this.transaction = new TransactionTemplate(transactionManager);
        this.metrics = metrics;
    }

    public void handle(TaskEnvelope envelope) {
        QueueWorkerContext.run(envelope, message -> {
            GenerationBatch batch = batches.findById(message.unitId()).orElse(null);
            if (batch == null) {
                log.warn("생성할 묶음 행이 없음 — 무시");
                return;
            }
            if (batch.status() == GenerationBatch.Status.PENDING) {
                // 묶음을 꺼냈다 — 같은 퀴즈 생성 작업의 다음 묶음을 생성 큐에 세운다
                releaser.started(Stage.GENERATE, batch.id(), batch.jobId());
                generate(envelope, batch);
            } else if (batch.status() == GenerationBatch.Status.GENERATED) {
                // 생성이 끝난 묶음을 다시 받았다 — 필터 큐 발행이 유실됐을 수 있다
                releaser.resend(Stage.FILTER, batch.jobId());
            }
        });
    }

    private void generate(TaskEnvelope envelope, GenerationBatch batch) {
        GenerationChunk chunk = chunks.findById(batch.chunkId())
                .orElseThrow(() -> new IllegalStateException("묶음의 청크가 없음: " + batch.chunkId()));
        // 잡이 진행 중이 아니거나 파일이 이미 끝났으면 생성 LLM 을 부르기 전에 재전달 없이 묶음 실패(DEV-697·DEV-705)
        String stop = QueueJobGuard.stopReason(jobRepository.findById(batch.jobId()), batch.jobId(),
                chunkings.find(batch.jobId(), batch.fileId()), batch.fileId());
        if (stop != null) {
            log.warn("묶음 생성 중단 — {} [chunk={}, batch={}]", stop, chunk.seq(), batch.batchIndex());
            failBatch(batch, stop, chunkCompletion, fileCompletion, batches, transaction, metrics);
            return;
        }
        StagedChunkRunner.GeneratedBatch generated;
        try {
            StagedTrack track = StagedTrack.ofStored(settings, chunk.knowledgeType());
            generated = runner.generateBatch(chunk.text(), QueueJson.sentences(chunk.sentencesJson()),
                    localConcepts(batch), track.prompts(), settings.models(), settings.options().quizzesPerConcept(),
                    chunk.seq());
        } catch (RuntimeException e) {
            if (!QueueFailures.isPermanent(e, envelope, maxReceive)) {
                throw QueueFailures.retryLater(e);
            }
            // 영구 실패 ERROR 는 QueueFailures 가 남긴다
            failBatch(batch, FileCompletion.messageOf(e), chunkCompletion, fileCompletion, batches, transaction, metrics);
            return;
        }
        if (batches.markGenerated(batch.id(), QueueJson.write(generated.quizzes()), generated.dropped())) {
            releaser.release(Stage.FILTER, batch.jobId());
        }
    }

    // 묶음 개념을 묶음 안 번호 1..k 로 — 문항의 conceptIndex 도 이 번호다(필터·공개에서 묶음 개념 순서로 되돌린다)
    static List<Concept> localConcepts(GenerationBatch batch) {
        List<QueueJson.BatchConcept> concepts = QueueJson.concepts(batch.conceptsJson());
        List<Concept> local = new ArrayList<>(concepts.size());
        for (int i = 0; i < concepts.size(); i++) {
            local.add(new Concept(i + 1, concepts.get(i).name(), concepts.get(i).definition()));
        }
        return local;
    }

    // 묶음 FAILED 와 청크·파일 카운터를 한 트랜잭션에 — 모든 청크가 끝났으면 커밋 뒤 파일 마무리
    static void failBatch(GenerationBatch batch, String message, ChunkCompletion chunkCompletion,
                          FileCompletion fileCompletion, GenerationBatchRepository batches,
                          TransactionTemplate transaction, QueueMetrics metrics) {
        Boolean allDone = transaction.execute(status -> {
            if (!batches.markFailed(batch.id(), message)) {
                return false;
            }
            metrics.unitFailed("batch");
            return chunkCompletion.batchFinished(batch.chunkId(), batch.jobId(), batch.fileId(), true);
        });
        if (Boolean.TRUE.equals(allDone)) {
            fileCompletion.complete(batch.jobId(), batch.fileId());
        }
    }

}
