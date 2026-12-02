package kr.moondeuk.api.review.generation.queue.application;

import java.util.List;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import kr.moondeuk.api.review.generation.queue.domain.GenerationWindow;
import kr.moondeuk.api.review.generation.queue.repository.GenerationWindowRepository;
import kr.moondeuk.api.shared.infrastructure.queue.TaskQueue;

// 전사 창 번갈아 내보내기 — transcribe-window 큐에는 퀴즈 생성 작업마다 inLine 개(기본 1)만 세우고 나머지는 창 행으로 큐 밖에 둔다.
// 큐가 하나라 큰 문서가 창을 전부 먼저 세우면 뒤에 온 퀴즈 생성 작업이 그 뒤에서 기다린다(11/11 운영: 166창 뒤 24쪽 문서 첫 문항 27분).
// 규칙은 하나다 — "이 퀴즈 생성 작업의 창이 큐에 inLine 개보다 적게 서 있으면 큐 밖 창을 먼저 잘린 순서로 세운다". 세 곳이 부른다:
//   파일 준비 워커 — 창을 자를 때마다          전사 워커 — 창을 꺼낼 때마다(꺼낸 자리를 다음 창이 채운다)
//   정체 감시     — 1분마다, 큐 밖 창이 남은 퀴즈 생성 작업 전부(꺼낸 뒤 다음 창을 세우기 전에 죽은 경우를 잇는다)
// 큐에는 퀴즈 생성 작업마다 같은 수만 서 있으므로 워커가 번갈아 꺼낸다. 혼자일 때는 꺼내자마자 다음 창이 서므로 동시 처리 자리가 놀지 않는다.
// 세웠다는 표시(published_at)를 커밋한 뒤 메시지를 낸다 — 그 사이 죽으면 정체 감시가 PENDING 창을 다시 낸다(기존 경로).
// inLine 이 0 이면 큐 밖 창을 전부 세운다 — 예전처럼 자르는 대로 다 내보낸다(끄는 스위치).
@Component
public class TranscribeWindowReleaser {

    private final GenerationWindowRepository windows;
    private final TaskQueue taskQueue;
    private final int inLine;

    public TranscribeWindowReleaser(GenerationWindowRepository windows, TaskQueue taskQueue,
                                    @Value("${app.review.generation.queue.transcribe.in-line-per-job:1}") int inLine) {
        this.windows = windows;
        this.taskQueue = taskQueue;
        this.inLine = inLine;
    }

    // 세운 창 수
    public int release(String jobId) {
        List<GenerationWindow> released = windows.release(jobId, inLine);
        released.forEach(window -> taskQueue.publish(GenerationQueues.TRANSCRIBE_WINDOW,
                new QueueMessage(window.jobId(), window.fileId(), window.id()).toJson()));
        return released.size();
    }
}
