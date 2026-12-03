package kr.moondeuk.api.review.generation.queue.application;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;

import kr.moondeuk.api.review.generation.queue.domain.GenerationBatch;
import kr.moondeuk.api.review.generation.queue.domain.GenerationChunk;
import kr.moondeuk.api.review.generation.queue.domain.GenerationChunking;
import kr.moondeuk.api.review.generation.queue.domain.GenerationWindow;
import kr.moondeuk.api.review.generation.queue.repository.FairReleaseRepository;
import kr.moondeuk.api.review.generation.queue.repository.FairReleaseRepository.Stage;
import kr.moondeuk.api.review.generation.queue.repository.GenerationBatchRepository;
import kr.moondeuk.api.review.generation.queue.repository.GenerationChunkRepository;
import kr.moondeuk.api.review.generation.queue.repository.GenerationChunkingRepository;
import kr.moondeuk.api.review.generation.queue.repository.GenerationWindowRepository;
import kr.moondeuk.api.shared.infrastructure.queue.InMemoryTaskQueue;
import kr.moondeuk.api.support.AbstractPersistenceTest;

// 번갈아 내보내기 — 어느 단계든, 큰 퀴즈 생성 작업(단위 5개)이 먼저 단위를 만든 뒤 작은 작업(단위 2개)이 들어왔을 때 워커 하나가 꺼내는 순서.
// 워커는 꺼낸 표시와 다음 단위 세우기(FairReleaser.started)만 흉내 낸다 — 단계별 처리 내용은 각 워커 테스트가 본다.
class FairReleaserTest extends AbstractPersistenceTest {

    @Autowired
    FairReleaseRepository fairRelease;

    @Autowired
    GenerationWindowRepository windows;

    @Autowired
    GenerationChunkingRepository chunkings;

    @Autowired
    GenerationChunkRepository chunks;

    @Autowired
    GenerationBatchRepository batches;

    final InMemoryTaskQueue queue = InMemoryTaskQueue.manual();

    // 단위 하나를 그 단계의 "큐에 설 자격이 있는 상태"로 만든다 — 단위 ID 는 <이름>-<번호>, 파일 준비만 파일마다 한 단위
    private void create(Stage stage, String name, int index) {
        String id = name + "-" + index;
        String job = "job-" + name;
        switch (stage) {
            case PREPARE -> chunkings.insert(GenerationChunking.preparing(id, job, "file-" + id));
            case TRANSCRIBE -> windows.insertAll(List.of(GenerationWindow.pending(id, job, "file-" + name, index, 1, 5, id)));
            case CONCEPT -> chunks.insertAll(List.of(GenerationChunk.pending(id, job, "file-" + name, index, "t", "[]")));
            case GENERATE -> batches.insertAll(List.of(GenerationBatch.pending(id, "ch-" + name, job, "file-" + name, index,
                    "[]")));
            case FILTER -> {
                batches.insertAll(List.of(GenerationBatch.pending(id, "ch-" + name, job, "file-" + name, index, "[]")));
                batches.markGenerated(id, "[]", 0);
            }
        }
    }

    // 큰 작업의 단위 5개를 만든 뒤 작은 작업의 단위 2개를 만들고, 워커 하나가 큐가 빌 때까지 꺼낸 순서를 돌려준다
    private List<String> drainOrder(Stage stage, int inLine) {
        FairReleaser releaser = QueueTestSupport.releaser(fairRelease, queue, inLine);
        List<String> order = new ArrayList<>();
        queue.register(FairReleaser.queueOf(stage), envelope -> {
            QueueMessage message = QueueMessage.fromJson(envelope.body());
            String unitId = stage == Stage.PREPARE
                    ? chunkings.find(message.jobId(), message.fileId()).orElseThrow().id() : message.unitId();
            order.add(unitId);
            releaser.started(stage, unitId, message.jobId());
        });
        for (int i = 0; i < 5; i++) {
            create(stage, "big", i);
            releaser.release(stage, "job-big");
        }
        for (int i = 0; i < 2; i++) {
            create(stage, "small", i);
            releaser.release(stage, "job-small");
        }
        queue.drain(FairReleaser.queueOf(stage));
        return order;
    }

    @ParameterizedTest
    @EnumSource(Stage.class)
    void 퀴즈_생성_작업마다_큐에_단위_하나면_큰_작업과_작은_작업을_번갈아_꺼낸다(Stage stage) {
        // when
        List<String> order = drainOrder(stage, 1);

        // then — 작은 작업은 큰 작업의 둘째 단위 뒤에 끝난다
        assertThat(order).containsExactly("big-0", "small-0", "big-1", "small-1", "big-2", "big-3", "big-4");
    }

    @ParameterizedTest
    @EnumSource(Stage.class)
    void 전부_세우면_먼저_온_큰_작업이_끝난_뒤에야_작은_작업을_꺼낸다(Stage stage) {
        // when
        List<String> order = drainOrder(stage, 0);

        // then
        assertThat(order).containsExactly("big-0", "big-1", "big-2", "big-3", "big-4", "small-0", "small-1");
    }

    @Test
    void 세웠다고_적힌_단위의_메시지를_다시_내고_모자라면_더_세운다() {
        // given — ch-0 은 세웠다고 적혔는데 메시지가 유실됐다
        chunks.insertAll(List.of(GenerationChunk.pending("ch-0", "job-1", "file-1", 0, "t", "[]"),
                GenerationChunk.pending("ch-1", "job-1", "file-1", 1, "t", "[]")));
        fairRelease.release(Stage.CONCEPT, "job-1", 1);
        FairReleaser releaser = QueueTestSupport.releaser(fairRelease, queue, 1);

        // when
        releaser.resend(Stage.CONCEPT, "job-1");

        // then — ch-0 메시지만 다시 나가고, 이미 하나 서 있으니 ch-1 은 세우지 않는다
        assertThat(queue.pending(GenerationQueues.CONCEPT)).extracting(QueueMessage::fromJson)
                .extracting(QueueMessage::unitId).containsExactly("ch-0");
    }
}
