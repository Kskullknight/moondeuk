package kr.moondeuk.api.review.generation.queue.application;

import kr.moondeuk.api.review.generation.queue.repository.FairReleaseRepository.Stage;
import kr.moondeuk.api.review.generation.queue.repository.FairReleaseRepository;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import java.time.Duration;
import java.util.ArrayDeque;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.jpa.test.autoconfigure.TestEntityManager;
import org.springframework.transaction.PlatformTransactionManager;

import kr.moondeuk.api.review.generation.domain.QuizGenerationJob;
import kr.moondeuk.api.review.generation.domain.sentence.FragmentSplitter.Fragment;
import kr.moondeuk.api.review.generation.queue.domain.GenerationBatch;
import kr.moondeuk.api.review.generation.queue.domain.GenerationChunk;
import kr.moondeuk.api.review.generation.queue.domain.GenerationChunking;
import kr.moondeuk.api.review.generation.queue.repository.GenerationBatchRepository;
import kr.moondeuk.api.review.generation.queue.repository.GenerationChunkRepository;
import kr.moondeuk.api.review.generation.queue.repository.GenerationChunkingRepository;
import kr.moondeuk.api.review.generation.repository.QuizGenerationJobRepository;
import kr.moondeuk.api.review.quiz.domain.QuizFolder;
import kr.moondeuk.api.review.quiz.repository.QuizFolderRepository;
import kr.moondeuk.api.review.topic.domain.ConceptRepository;
import kr.moondeuk.api.review.topic.domain.KnowledgeType;
import kr.moondeuk.api.review.topic.domain.Topic;
import kr.moondeuk.api.review.topic.domain.TopicRepository;
import kr.moondeuk.api.shared.infrastructure.queue.InMemoryTaskQueue;
import kr.moondeuk.api.shared.infrastructure.queue.QueueProperties;
import kr.moondeuk.api.shared.infrastructure.queue.TaskEnvelope;
import kr.moondeuk.api.support.AbstractPersistenceTest;
import kr.moondeuk.api.support.FakeLlmClient;

// ③ 개념(DEV-694) — 청크에서 개념을 뽑아 주제·개념 행을 만들고(문항이 그 ID 를 가리킨다) 개념 10개마다 묶음을 두어 생성 메시지를 낸다.
// 개념이 없으면 건너뜀, 라우트가 단어장이면 단어 항목만. 종결(건너뜀·단어장·실패)은 파일 카운터를 올린다.
class ConceptWorkerTest extends AbstractPersistenceTest {

    @Autowired
    FairReleaseRepository fairRelease;

    @Autowired
    GenerationChunkingRepository chunkings;

    @Autowired
    GenerationChunkRepository chunks;

    @Autowired
    GenerationBatchRepository batches;

    @Autowired
    QuizGenerationJobRepository jobRepository;

    @Autowired
    QuizFolderRepository folderRepository;

    @Autowired
    TopicRepository topics;

    @Autowired
    ConceptRepository concepts;

    @Autowired
    PlatformTransactionManager transactionManager;

    @Autowired
    TestEntityManager em;

    final FakeLlmClient llmClient = new FakeLlmClient();
    final FileCompletion fileCompletion = mock(FileCompletion.class);
    final InMemoryTaskQueue queue = InMemoryTaskQueue.manual();
    final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    QuizGenerationJob job;

    private static final String TEXT = "세포는 생명의 기본 단위다.\n핵은 유전 물질을 담는다.";
    private static final List<Fragment> SENTENCES = List.of(new Fragment(0, 0, "p3", "세포는 생명의 기본 단위다."),
            new Fragment(1, 0, "p4", "핵은 유전 물질을 담는다."));

    @BeforeEach
    void setUp() {
        job = QuizGenerationJob.start("member-1", "1주차", List.of(new QuizGenerationJob.JobFile("file-1", "a.pdf", 1)));
        job.useQueuePipeline();
        job.run();
        QuizFolder folder = QuizFolder.createEmpty("member-1", "1주차", List.of(), job.getId());
        folderRepository.save(folder);
        job.attachFolder(folder.getId());
        jobRepository.save(job);
        chunkings.insert(GenerationChunking.preparing("c-1", job.getId(), "file-1"));
        chunkings.startWindows("c-1", 1, GenerationChunking.Status.TRANSCRIBING);
        chunkings.advance("c-1", 0, 1, "{}", 1, 2, GenerationChunking.Status.CHUNKED);
        chunks.insertAll(List.of(GenerationChunk.pending("ch-1", job.getId(), "file-1", 1, TEXT,
                QueueJson.write(SENTENCES))));
        em.flush();
        em.clear();
    }

    private ConceptWorker worker(boolean routerEnabled) {
        return worker(routerEnabled, 0);
    }

    // inLine — 퀴즈 생성 작업마다 큐에 세워 둘 메시지 수. 0 이면 만드는 대로 전부 세운다
    private ConceptWorker worker(boolean routerEnabled, int inLine) {
        QueueTestSupport.StagedLlm stages = QueueTestSupport.stages(llmClient);
        QueueProperties properties = new QueueProperties(QueueProperties.Transport.MEMORY, 20, Map.of(
                GenerationQueues.CONCEPT, new QueueProperties.Spec("", 4, Duration.ofSeconds(180), 3)));
        return new ConceptWorker(chunks, chunkings, batches, jobRepository, topics, concepts, stages.concept(), stages.route(),
                stages.runner(), QueueTestSupport.settings(routerEnabled), new ChunkCompletion(chunkings, chunks),
                fileCompletion, QueueTestSupport.releaser(fairRelease, queue, inLine), properties, transactionManager,
                new QueueMetrics(registry));
    }

    private static TaskEnvelope envelope(String jobId, int receiveCount) {
        return new TaskEnvelope(GenerationQueues.CONCEPT, "m-1", new QueueMessage(jobId, "file-1", "ch-1").toJson(),
                receiveCount);
    }

    private static String conceptsJson(int count) {
        StringBuilder items = new StringBuilder();
        for (int i = 1; i <= count; i++) {
            items.append(i == 1 ? "" : ",").append("\"개념").append(i).append(": 정의").append(i).append('"');
        }
        return "{\"title\":\"세포 구조\",\"learningGoal\":\"세포 이해\",\"concepts\":[" + items + "]}";
    }

    @Nested
    class 개념_추출 {

        @Test
        void 주제와_개념_행을_만들고_개념_10개마다_묶음을_두어_생성_메시지를_낸다() {
            // given
            QueueTestSupport.respond(llmClient, "concepts", conceptsJson(12));

            // when
            worker(false).handle(envelope(job.getId(), 1));

            // then
            GenerationChunk chunk = chunks.findById("ch-1").orElseThrow();
            assertThat(chunk.status()).isEqualTo(GenerationChunk.Status.CONCEPTED);
            assertThat(chunk.title()).isEqualTo("세포 구조");
            assertThat(chunk.batchesTotal()).isEqualTo(2);
            Topic topic = topics.findAllByFolderId(job.getFolderId()).get(0);
            assertThat(topic.getId()).isEqualTo("ch-1");
            assertThat(topic.getTitle()).isEqualTo("세포 구조");
            assertThat(topic.getKnowledgeType()).isEqualTo(KnowledgeType.FACT);
            assertThat(topic.getSourceText()).isEqualTo("<<<PAGE 3>>>\n세포는 생명의 기본 단위다.\n<<<PAGE 4>>>\n핵은 유전 물질을 담는다.");
            assertThat(concepts.findAllByTopicIdIn(List.of("ch-1"))).hasSize(12);
            List<GenerationBatch> rows = batches.findAllByChunk("ch-1");
            assertThat(rows).hasSize(2);
            assertThat(QueueJson.concepts(rows.get(0).conceptsJson())).extracting(QueueJson.BatchConcept::index)
                    .containsExactly(1, 2, 3, 4, 5, 6, 7, 8, 9, 10);
            assertThat(QueueJson.concepts(rows.get(1).conceptsJson())).extracting(QueueJson.BatchConcept::name)
                    .containsExactly("개념11", "개념12");
            assertThat(queue.pending(GenerationQueues.GENERATE)).extracting(QueueMessage::fromJson)
                    .extracting(QueueMessage::unitId).containsExactly(rows.get(0).id(), rows.get(1).id());
        }

        @Test
        void 청크를_꺼내면_다음_청크를_개념_큐에_세우고_묶음은_생성_큐에_하나만_세운다() {
            // given — ch-1 이 개념 큐에 서 있고 ch-2 는 큐 밖에서 기다린다
            chunks.insertAll(List.of(GenerationChunk.pending("ch-2", job.getId(), "file-1", 2, TEXT,
                    QueueJson.write(SENTENCES))));
            fairRelease.release(Stage.CONCEPT, job.getId(), 1);
            QueueTestSupport.respond(llmClient, "concepts", conceptsJson(12));

            // when
            worker(false, 1).handle(envelope(job.getId(), 1));

            // then — 묶음은 2개 만들었지만 생성 큐에는 첫 묶음만
            assertThat(queue.pending(GenerationQueues.CONCEPT)).extracting(QueueMessage::fromJson)
                    .extracting(QueueMessage::unitId).containsExactly("ch-2");
            List<GenerationBatch> rows = batches.findAllByChunk("ch-1");
            assertThat(rows).hasSize(2);
            assertThat(queue.pending(GenerationQueues.GENERATE)).extracting(QueueMessage::fromJson)
                    .extracting(QueueMessage::unitId).containsExactly(rows.get(0).id());
        }

        @Test
        void 이미_개념을_뽑았으면_남은_묶음의_다음_단계_메시지만_다시_낸다() {
            // given
            QueueTestSupport.respond(llmClient, "concepts", conceptsJson(12));
            ConceptWorker worker = worker(false);
            worker.handle(envelope(job.getId(), 1));
            GenerationBatch first = batches.findAllByChunk("ch-1").get(0);
            batches.markGenerated(first.id(), "[]", 0);

            // when
            worker.handle(envelope(job.getId(), 2));

            // then
            assertThat(llmClient.structuredPrompts).hasSize(1);
            assertThat(queue.pending(GenerationQueues.GENERATE)).hasSize(3);
            assertThat(queue.pending(GenerationQueues.FILTER)).extracting(QueueMessage::fromJson)
                    .extracting(QueueMessage::unitId).containsExactly(first.id());
        }
    }

    @Nested
    class 종결 {

        @Test
        void 개념이_없으면_건너뛰고_마지막_청크면_파일_마무리를_부른다() {
            // given
            QueueTestSupport.respond(llmClient, "concepts", "{\"title\":\"목차\",\"learningGoal\":\"\",\"concepts\":[]}");

            // when
            worker(false).handle(envelope(job.getId(), 1));

            // then
            assertThat(chunks.findById("ch-1").orElseThrow().status()).isEqualTo(GenerationChunk.Status.SKIPPED);
            assertThat(topics.findAllByFolderId(job.getFolderId())).isEmpty();
            assertThat(chunkings.find(job.getId(), "file-1").orElseThrow().status())
                    .isEqualTo(GenerationChunking.Status.ALL_CHUNKS_DONE);
            verify(fileCompletion).complete(job.getId(), "file-1");
        }

        @Test
        void 라우트가_단어장이면_개념_없이_단어_항목과_주제만_남기고_끝낸다() {
            // given
            String vocab = "apple - 사과\nbanana - 바나나\ncherry - 체리\ngrape - 포도\nlemon - 레몬";
            chunks.markFailed("ch-1", "concept", "다른 청크로 교체");
            chunks.insertAll(List.of(GenerationChunk.pending("ch-2", job.getId(), "file-1", 2, vocab,
                    QueueJson.write(List.of(new Fragment(0, 0, null, vocab))))));
            QueueTestSupport.respond(llmClient, "knowledge_type", "{\"knowledgeType\":\"VOCAB\",\"reason\":\"단어 목록\"}");

            // when
            worker(true).handle(new TaskEnvelope(GenerationQueues.CONCEPT, "m-2",
                    new QueueMessage(job.getId(), "file-1", "ch-2").toJson(), 1));

            // then
            GenerationChunk chunk = chunks.findById("ch-2").orElseThrow();
            assertThat(chunk.status()).isEqualTo(GenerationChunk.Status.COMPLETED);
            assertThat(chunk.knowledgeType()).isEqualTo("VOCAB");
            assertThat(QueueJson.vocab(chunk.vocabJson())).hasSize(5);
            assertThat(topics.findAllByFolderId(job.getFolderId())).extracting(Topic::getId, Topic::getKnowledgeType)
                    .containsExactly(org.assertj.core.api.Assertions.tuple("ch-2", KnowledgeType.VOCAB));
            assertThat(queue.pending(GenerationQueues.GENERATE)).isEmpty();
        }

        @Test
        void 일시_오류는_던지고_청크는_그대로다() {
            // given
            llmClient.structuredErrors.put("concepts", new ArrayDeque<>(List.of(new IllegalStateException("타임아웃"))));

            // when & then
            assertThatThrownBy(() -> worker(false).handle(envelope(job.getId(), 1)))
                    .isInstanceOf(IllegalStateException.class);
            assertThat(chunks.findById("ch-1").orElseThrow().status()).isEqualTo(GenerationChunk.Status.PENDING);
            verify(fileCompletion, never()).complete(job.getId(), "file-1");
        }

        @Test
        void 마지막_수신이면_개념_단계_실패로_끝내고_파일_카운터를_올린다() {
            // given
            llmClient.structuredErrors.put("concepts", new ArrayDeque<>(List.of(new IllegalStateException("타임아웃"))));

            // when
            worker(false).handle(envelope(job.getId(), 3));

            // then
            GenerationChunk chunk = chunks.findById("ch-1").orElseThrow();
            assertThat(chunk.status()).isEqualTo(GenerationChunk.Status.FAILED);
            assertThat(chunk.stage()).isEqualTo("concept");
            assertThat(registry.get("quiz.generation.queue.unit_failed").tag("stage", "chunk").counter().count()).isEqualTo(1);
            assertThat(chunkings.find(job.getId(), "file-1").orElseThrow().chunksDone()).isEqualTo(1);
            verify(fileCompletion).complete(job.getId(), "file-1");
        }

        @Test
        void 잡_행이_없으면_LLM_을_부르지_않고_첫_수신에_개념_단계_실패로_끝낸다() {
            // given
            jobRepository.deleteById(job.getId());
            em.flush();
            em.clear();

            // when
            worker(true).handle(envelope(job.getId(), 1));

            // then
            assertThat(llmClient.structuredPrompts).isEmpty();
            GenerationChunk chunk = chunks.findById("ch-1").orElseThrow();
            assertThat(chunk.status()).isEqualTo(GenerationChunk.Status.FAILED);
            assertThat(chunk.stage()).isEqualTo("concept");
            assertThat(chunkings.find(job.getId(), "file-1").orElseThrow().chunksDone()).isEqualTo(1);
            verify(fileCompletion).complete(job.getId(), "file-1");
        }

        // DEV-705: 파일이 이미 실패했으면 개념을 뽑아도 둘 곳이 없다 — 주제 행도 만들지 않고, 파일 마무리도 부르지 않는다
        @Test
        void 파일이_이미_실패했으면_LLM_을_부르지_않고_첫_수신에_개념_단계_실패로_끝낸다() {
            // given
            chunkings.markFailed("c-1", "UNKNOWN", "청킹이 거듭 실패");
            QueueTestSupport.respond(llmClient, "concepts", conceptsJson(3));

            // when
            worker(true).handle(envelope(job.getId(), 1));

            // then
            assertThat(llmClient.structuredPrompts).isEmpty();
            GenerationChunk chunk = chunks.findById("ch-1").orElseThrow();
            assertThat(chunk.status()).isEqualTo(GenerationChunk.Status.FAILED);
            assertThat(chunk.errorMessage()).isEqualTo("파일이 이미 끝남: file-1 (FAILED)");
            assertThat(topics.findAllByFolderId(job.getFolderId())).isEmpty();
            assertThat(chunkings.find(job.getId(), "file-1").orElseThrow().status())
                    .isEqualTo(GenerationChunking.Status.FAILED);
            verify(fileCompletion, never()).complete(job.getId(), "file-1");
        }

        @Test
        void 잡이_진행_중이_아니면_LLM_을_부르지_않고_첫_수신에_개념_단계_실패로_끝낸다() {
            // given
            job.fail("다른 파일이 먼저 끝나 잡이 실패로 끝남");
            jobRepository.save(job);
            em.flush();
            em.clear();

            // when
            worker(true).handle(envelope(job.getId(), 1));

            // then
            assertThat(llmClient.structuredPrompts).isEmpty();
            GenerationChunk chunk = chunks.findById("ch-1").orElseThrow();
            assertThat(chunk.status()).isEqualTo(GenerationChunk.Status.FAILED);
            assertThat(chunk.errorMessage()).isEqualTo("잡이 진행 중이 아님: " + job.getId() + " (FAILED)");
            verify(fileCompletion).complete(job.getId(), "file-1");
        }
    }
}
