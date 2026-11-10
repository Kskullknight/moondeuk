package kr.moondeuk.api.shared.infrastructure.queue;

// 큐 메시지 하나를 처리한다(DEV-694). 정상 반환 = ACK. 예외 = 재전달(가시성을 30초×수신 횟수로 줄여 곧) — 최대 수신 횟수를 넘기면 DLQ.
// 영구 오류는 던지지 말고 DB 에 실패를 기록한 뒤 정상 반환해야 한다. 마지막 시도인지는 envelope.receiveCount() 로 안다.
// 이 태스크가 처리할 수 없는 메시지(모르는 버전 등)는 UnsupportedTaskException 을 던진다 — ACK 없이 가시성 0 으로 바로 반납된다(DEV-705).
// 일시 오류(DB 커넥션·벤더 429/5xx·타임아웃)는 TransientTaskException 으로 던진다 — 백오프 없이 큐 가시성 그대로 재전달된다(DEV-705).
@FunctionalInterface
public interface TaskHandler {

    void handle(TaskEnvelope envelope);
}
