package kr.moondeuk.api.review.generation.queue.application;

import java.util.List;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import kr.moondeuk.api.review.generation.queue.repository.FairReleaseRepository;
import kr.moondeuk.api.review.generation.queue.repository.FairReleaseRepository.Stage;
import kr.moondeuk.api.review.generation.queue.repository.FairReleaseRepository.Unit;
import kr.moondeuk.api.shared.infrastructure.queue.TaskQueue;
import lombok.extern.slf4j.Slf4j;

// 번갈아 내보내기 — 큐마다 퀴즈 생성 작업 하나가 세워 둘 수 있는 메시지를 inLine 개(기본 1)로 묶고 나머지 단위는 행으로 큐 밖에 둔다.
// 큐가 단계마다 하나라, 큰 문서가 단위를 한꺼번에 세우면 뒤에 온 퀴즈 생성 작업이 그 뒤에서 기다린다
// (11/11 운영: 전사 창 166개 뒤 24쪽 문서 첫 문항 27분). 규칙은 단계마다 같다 —
//   "이 퀴즈 생성 작업의 단위가 이 큐에 inLine 개보다 적게 서 있으면 큐 밖 단위를 먼저 만든 순서로 세운다".
// 부르는 곳: 단위를 만든 쪽(만든 직후), 그 단계 워커(단위를 꺼낼 때 — 꺼낸 자리를 다음 단위가 채운다), 정체 감시(1분마다 — 꺼낸 뒤
// 다음 단위를 세우기 전에 죽은 경우를 잇는다). 큐에는 퀴즈 생성 작업마다 같은 수만 서 있으므로 워커가 번갈아 꺼내고,
// 혼자일 때는 꺼내자마자 다음 단위가 서므로 동시 처리 자리가 놀지 않는다.
//   파일 준비(prepare-file)  파일      전사(transcribe-window)  창      개념(concept)  청크
//   생성(generate)           묶음      필터(filter)             묶음
// 청킹 신호(chunk-input)는 대상이 아니다 — 신호 하나가 창 windows-per-tx 개까지만 처리하고 다음 신호를 큐 맨 뒤에 내며,
// 파일 임대로 한 파일이 동시에 한 자리만 쓴다.
// 세웠다는 표시를 커밋한 뒤 메시지를 낸다 — 그 사이 죽으면 정체 감시가 그 단계의 멈춘 단위로 다시 낸다(기존 경로).
// inLine 이 0 이면 큐 밖 단위를 전부 세운다 — 예전처럼 만드는 대로 다 내보낸다(끄는 스위치).
@Slf4j
@Component
public class FairReleaser {

    private final FairReleaseRepository repository;
    private final TaskQueue taskQueue;
    private final QueueMetrics metrics;
    private final int inLine;

    public FairReleaser(FairReleaseRepository repository, TaskQueue taskQueue, QueueMetrics metrics,
                        @Value("${app.review.generation.queue.in-line-per-job:1}") int inLine) {
        this.repository = repository;
        this.taskQueue = taskQueue;
        this.metrics = metrics;
        this.inLine = inLine;
    }

    // 세운 단위 수
    public int release(Stage stage, String jobId) {
        List<Unit> released = repository.release(stage, jobId, inLine);
        released.forEach(unit -> publish(stage, unit));
        return released.size();
    }

    // 커밋 뒤 발행 자리 — 실패해도 던지지 않는다(결과는 이미 커밋됐다). 못 세운 단위는 정체 감시가 잇는다
    public void releaseQuietly(Stage stage, String jobId) {
        try {
            release(stage, jobId);
        } catch (RuntimeException e) {
            log.warn("내보내기 실패 — 정체 감시가 잇는다 [stage={}, job={}]", stage, jobId, e);
        }
    }

    // 워커가 단위를 꺼냈다 — 꺼낸 시각을 남기고(처음 꺼낼 때만 기다린 시간을 잰다) 같은 퀴즈 생성 작업의 다음 단위를 세운다.
    // 재전달로 다시 받아도 부른다 — 큐에 이미 서 있으면 아무것도 안 하고, 앞선 수신이 세우기 전에 죽었으면 여기서 잇는다
    public void started(Stage stage, String unitId, String jobId) {
        repository.markStarted(stage, unitId).ifPresent(waited -> metrics.releaseWait(queueOf(stage), waited));
        release(stage, jobId);
    }

    // 세웠다고 적힌 단위의 메시지를 다시 내고 모자라면 더 세운다 — 앞 단계 메시지를 다시 받아 "커밋 뒤 발행이 유실됐을 수 있는" 자리에서 쓴다.
    // 메시지가 살아 있었다면 중복이지만 워커가 행 상태로 흡수한다
    public void resend(Stage stage, String jobId) {
        repository.inLine(stage, jobId).forEach(unit -> publish(stage, unit));
        release(stage, jobId);
    }

    private void publish(Stage stage, Unit unit) {
        QueueMessage message = stage == Stage.PREPARE ? QueueMessage.ofFile(unit.jobId(), unit.fileId())
                : new QueueMessage(unit.jobId(), unit.fileId(), unit.id());
        taskQueue.publish(queueOf(stage), message.toJson());
    }

    static String queueOf(Stage stage) {
        return switch (stage) {
            case PREPARE -> GenerationQueues.PREPARE_FILE;
            case TRANSCRIBE -> GenerationQueues.TRANSCRIBE_WINDOW;
            case CONCEPT -> GenerationQueues.CONCEPT;
            case GENERATE -> GenerationQueues.GENERATE;
            case FILTER -> GenerationQueues.FILTER;
        };
    }
}
