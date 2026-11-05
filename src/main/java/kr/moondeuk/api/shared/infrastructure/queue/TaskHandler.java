package kr.moondeuk.api.shared.infrastructure.queue;

// 큐 메시지 하나를 처리한다(DEV-694). 정상 반환 = ACK. 예외 = 재전달(가시성 만료 뒤) — 최대 수신 횟수를 넘기면 DLQ.
// 영구 오류는 던지지 말고 DB 에 실패를 기록한 뒤 정상 반환해야 한다. 마지막 시도인지는 envelope.receiveCount() 로 안다.
@FunctionalInterface
public interface TaskHandler {

    void handle(TaskEnvelope envelope);
}
