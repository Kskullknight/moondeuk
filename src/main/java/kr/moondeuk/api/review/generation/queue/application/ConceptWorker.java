package kr.moondeuk.api.review.generation.queue.application;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;

import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import kr.moondeuk.api.review.generation.application.staged.ConceptStage;
import kr.moondeuk.api.review.generation.application.staged.RouteStage;
import kr.moondeuk.api.review.generation.application.staged.StagedChunkRunner;
import kr.moondeuk.api.review.generation.application.staged.StagedSettings;
import kr.moondeuk.api.review.generation.domain.QuizGenerationJob;
import kr.moondeuk.api.review.generation.domain.sentence.FragmentSplitter.Fragment;
import kr.moondeuk.api.review.generation.domain.staged.ChunkOutcome;
import kr.moondeuk.api.review.generation.domain.staged.ChunkOutcome.ChunkStatus;
import kr.moondeuk.api.review.generation.domain.staged.StagedGeneration;
import kr.moondeuk.api.review.generation.queue.domain.GenerationBatch;
import kr.moondeuk.api.review.generation.queue.domain.GenerationChunk;
import kr.moondeuk.api.review.generation.queue.repository.GenerationBatchRepository;
import kr.moondeuk.api.review.generation.queue.repository.GenerationChunkRepository;
import kr.moondeuk.api.review.generation.queue.repository.GenerationChunkingRepository;
import kr.moondeuk.api.review.generation.repository.QuizGenerationJobRepository;
import kr.moondeuk.api.review.topic.domain.Concept;
import kr.moondeuk.api.review.topic.domain.ConceptRepository;
import kr.moondeuk.api.review.topic.domain.KnowledgeType;
import kr.moondeuk.api.review.topic.domain.Topic;
import kr.moondeuk.api.review.topic.domain.TopicRepository;
import kr.moondeuk.api.shared.infrastructure.queue.QueueProperties;
import kr.moondeuk.api.shared.infrastructure.queue.TaskEnvelope;
import kr.moondeuk.api.shared.infrastructure.queue.TaskQueue;
import lombok.extern.slf4j.Slf4j;

// ③ 개념 워커(DEV-694, concept). PENDING 청크 하나:
//   (트랙 라우터가 켜져 있으면 라우트로 지식 유형을 정해 그 트랙 프롬프트로) 개념을 뽑아,
//   - 개념이 있으면: 주제 행(ID = 청크 ID)·개념 행·개념 10개 묶음 행을 청크 CONCEPTED 와 한 트랜잭션에 쓰고, 커밋 뒤 묶음마다 generate.
//     문항이 이 주제·개념 ID 를 가리키므로 문항보다 먼저 저장한다.
//   - 개념이 없으면: SKIPPED(주제 없음).
//   - 단어장이면: 단어 항목만 남기고 COMPLETED(주제 행만 — 개념·문항은 파일 마무리에서 파일 전체 100개 선별).
//   종결(건너뜀·단어장·실패)은 같은 트랜잭션에서 파일 카운터를 올리고, 모든 청크가 끝났으면 커밋 뒤 파일 마무리.
// 이미 CONCEPTED 면 남은 묶음의 다음 단계 메시지만 다시 낸다. 일시 오류는 던지고, 영구·마지막 수신이면 개념 단계 실패.
@Slf4j
@Component
public class ConceptWorker {

    private static final int BATCH_CONCEPTS = StagedChunkRunner.GENERATE_BATCH_CONCEPTS;

    private final GenerationChunkRepository chunks;
    private final GenerationChunkingRepository chunkings;
    private final GenerationBatchRepository batches;
    private final QuizGenerationJobRepository jobRepository;
    private final TopicRepository topics;
    private final ConceptRepository concepts;
    private final ConceptStage conceptStage;
    private final RouteStage routeStage;
    private final StagedChunkRunner runner;
    private final StagedSettings settings;
    private final ChunkCompletion chunkCompletion;
    private final FileCompletion fileCompletion;
    private final TaskQueue taskQueue;
    private final int maxReceive;
    private final TransactionTemplate transaction;
    private final QueueMetrics metrics;

    public ConceptWorker(GenerationChunkRepository chunks, GenerationChunkingRepository chunkings,
                         GenerationBatchRepository batches,
                         QuizGenerationJobRepository jobRepository, TopicRepository topics, ConceptRepository concepts,
                         ConceptStage conceptStage, RouteStage routeStage, StagedChunkRunner runner,
                         StagedSettings settings, ChunkCompletion chunkCompletion, FileCompletion fileCompletion,
                         TaskQueue taskQueue, QueueProperties properties, PlatformTransactionManager transactionManager,
                         QueueMetrics metrics) {
        this.chunks = chunks;
        this.chunkings = chunkings;
        this.batches = batches;
        this.jobRepository = jobRepository;
        this.topics = topics;
        this.concepts = concepts;
        this.conceptStage = conceptStage;
        this.routeStage = routeStage;
        this.runner = runner;
        this.settings = settings;
        this.chunkCompletion = chunkCompletion;
        this.fileCompletion = fileCompletion;
        this.taskQueue = taskQueue;
        this.maxReceive = properties.spec(GenerationQueues.CONCEPT).maxReceive();
        this.transaction = new TransactionTemplate(transactionManager);
        this.metrics = metrics;
    }

    public void handle(TaskEnvelope envelope) {
        QueueWorkerContext.run(envelope, message -> {
            GenerationChunk chunk = chunks.findById(message.unitId()).orElse(null);
            if (chunk == null) {
                log.warn("개념을 뽑을 청크 행이 없음 — 무시");
                return;
            }
            if (chunk.status() == GenerationChunk.Status.PENDING) {
                extract(envelope, chunk);
            } else if (chunk.status() == GenerationChunk.Status.CONCEPTED) {
                republishBatches(chunk);
            }
        });
    }

    private void extract(TaskEnvelope envelope, GenerationChunk chunk) {
        // 잡이 진행 중이 아니거나 파일이 이미 끝났으면 분류·개념 LLM 을 부르기 전에 재전달 없이 실패로 끝낸다(DEV-697·DEV-705)
        Optional<QuizGenerationJob> job = jobRepository.findById(chunk.jobId());
        String stop = QueueJobGuard.stopReason(job, chunk.jobId(), chunkings.find(chunk.jobId(), chunk.fileId()),
                chunk.fileId());
        if (stop != null) {
            log.warn("청크 개념 단계 중단 — {} [chunk={}]", stop, chunk.seq());
            fail(chunk, stop);
            return;
        }
        String folderId = job.get().getFolderId();
        List<Fragment> sentences = QueueJson.sentences(chunk.sentencesJson());
        try {
            StagedTrack track = route(chunk);
            if (track.knowledgeType() == KnowledgeType.VOCAB) {
                vocab(chunk, folderId, sentences, track);
                return;
            }
            ConceptStage.Result result = conceptStage.run(chunk.text(), track.prompts(), settings.models().concept(),
                    settings.options().maxConceptsPerChunk(), chunk.seq());
            StagedGeneration.Topic topic = StagedGeneration.Topic.of(chunk.seq(), result.title(), result.learningGoal(),
                    StagedGeneration.sourceTextOf(sentences, chunk.text()), result.concepts(), List.of(),
                    track.knowledgeType());
            if (result.concepts().isEmpty()) {
                finish(chunk, () -> chunks.markSkipped(chunk.id(), topic.title(), result.learningGoal(),
                        track.knowledgeTypeName(), track.reason()));
                return;
            }
            conceptualize(chunk, folderId, topic, result.learningGoal(), track);
        } catch (RuntimeException e) {
            if (!QueueFailures.isPermanent(e, envelope, maxReceive)) {
                throw QueueFailures.retryLater(e);
            }
            // 영구 실패 ERROR 는 QueueFailures 가 남긴다
            fail(chunk, FileCompletion.messageOf(e));
        }
    }

    private void fail(GenerationChunk chunk, String message) {
        finish(chunk, () -> {
            boolean failed = chunks.markFailed(chunk.id(), "concept", message);
            if (failed) {
                metrics.unitFailed("chunk");
            }
            return failed;
        });
    }

    private StagedTrack route(GenerationChunk chunk) {
        if (settings.routing() == null) {
            return StagedTrack.of(settings, null, null);
        }
        RouteStage.Result route = routeStage.run(chunk.text(), settings.routing().routeSystem(),
                settings.routing().routeUser(), settings.models().route(), chunk.seq());
        return StagedTrack.of(settings, route.knowledgeType(), route.reason());
    }

    private void conceptualize(GenerationChunk chunk, String folderId, StagedGeneration.Topic topic,
                               String learningGoal, StagedTrack track) {
        List<GenerationBatch> rows = new ArrayList<>();
        List<StagedGeneration.TopicConcept> topicConcepts = topic.concepts();
        for (int from = 0; from < topicConcepts.size(); from += BATCH_CONCEPTS) {
            List<QueueJson.BatchConcept> slice = topicConcepts
                    .subList(from, Math.min(topicConcepts.size(), from + BATCH_CONCEPTS)).stream()
                    .map(c -> new QueueJson.BatchConcept(c.id(), c.index(), c.name(), c.definition()))
                    .toList();
            rows.add(GenerationBatch.pending(UUID.randomUUID().toString(), chunk.id(), chunk.jobId(), chunk.fileId(),
                    rows.size(), QueueJson.write(slice)));
        }
        Instant now = Instant.now();
        Boolean won = transaction.execute(status -> {
            if (!chunks.markConcepted(chunk.id(), topic.title(), learningGoal, topic.knowledgeType().name(),
                    track.reason(), rows.size())) {
                return false;
            }
            topics.saveAll(List.of(Topic.createWithId(chunk.id(), folderId, chunk.fileId(), chunk.seq(), topic.title(),
                    topic.sourceText(), topic.knowledgeType(), now)));
            concepts.saveAll(topicConcepts.stream()
                    .map(c -> Concept.createWithId(c.id(), chunk.id(), c.name(), c.definition(), now)).toList());
            batches.insertAll(rows);
            return true;
        });
        if (Boolean.TRUE.equals(won)) {
            log.info("청크 개념 [chunk={}, concepts={}, batches={}]", chunk.seq(), topicConcepts.size(), rows.size());
            rows.forEach(batch -> publish(GenerationQueues.GENERATE, batch));
        }
    }

    // 단어장 — 개념·생성·필터 없이 단어 항목만 남긴다. 단어 항목이 없으면 건너뜀, 폴백 개념 호출이 실패했으면 던져 재전달
    private void vocab(GenerationChunk chunk, String folderId, List<Fragment> sentences, StagedTrack track) {
        ChunkOutcome outcome = runner.vocab(chunk.seq(), chunk.text(), sentences, track.prompts(), settings.models(),
                track.reason());
        if (outcome.status() == ChunkStatus.FAILED) {
            throw new IllegalStateException("단어장 개념 폴백 실패: " + outcome.error());
        }
        String sourceText = StagedGeneration.sourceTextOf(sentences, chunk.text());
        String title = StagedGeneration.Topic.of(chunk.seq(), outcome.title(), outcome.learningGoal(), sourceText,
                List.of(), List.of(), KnowledgeType.VOCAB).title();
        if (outcome.status() == ChunkStatus.SKIPPED || outcome.vocab().isEmpty()) {
            finish(chunk, () -> chunks.markSkipped(chunk.id(), title, outcome.learningGoal(), GenerationChunk.VOCAB,
                    track.reason()));
            return;
        }
        finish(chunk, () -> {
            if (!chunks.markVocab(chunk.id(), title, outcome.learningGoal(), QueueJson.write(outcome.vocab()),
                    track.reason())) {
                return false;
            }
            topics.saveAll(List.of(Topic.createWithId(chunk.id(), folderId, chunk.fileId(), chunk.seq(), title, sourceText,
                    KnowledgeType.VOCAB, Instant.now())));
            return true;
        });
    }

    // 청크 종결과 파일 카운터를 한 트랜잭션에 — 모든 청크가 끝났으면 커밋 뒤 파일 마무리
    private void finish(GenerationChunk chunk, Supplier<Boolean> transition) {
        Boolean allDone = transaction.execute(status -> transition.get()
                && chunkCompletion.chunkFinished(chunk.jobId(), chunk.fileId()));
        if (Boolean.TRUE.equals(allDone)) {
            fileCompletion.complete(chunk.jobId(), chunk.fileId());
        }
    }

    private void republishBatches(GenerationChunk chunk) {
        for (GenerationBatch batch : batches.findAllByChunk(chunk.id())) {
            if (batch.status() == GenerationBatch.Status.PENDING) {
                publish(GenerationQueues.GENERATE, batch);
            } else if (batch.status() == GenerationBatch.Status.GENERATED) {
                publish(GenerationQueues.FILTER, batch);
            }
        }
    }

    private void publish(String queue, GenerationBatch batch) {
        taskQueue.publish(queue, new QueueMessage(batch.jobId(), batch.fileId(), batch.id()).toJson());
    }
}
