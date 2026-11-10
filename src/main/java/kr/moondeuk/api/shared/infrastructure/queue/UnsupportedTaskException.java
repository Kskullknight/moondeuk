package kr.moondeuk.api.shared.infrastructure.queue;

// 핸들러가 "이 태스크는 이 메시지를 처리할 수 없다"고 알리는 신호(DEV-705) — 예: 모르는 메시지 버전(배포 구간에 구·신 태스크가 같은 큐를 소비).
// 러너는 ACK 도, 실패 백오프도 하지 않고 가시성 0 으로 바로 돌려놓아 다른(새) 태스크가 받게 한다.
// 수신 횟수는 올라가므로 모든 태스크가 계속 던지면 maxReceive 뒤 DLQ 로 간다 — 영구 오류를 숨기는 데 쓰지 않는다.
public class UnsupportedTaskException extends RuntimeException {

    public UnsupportedTaskException(String message) {
        super(message);
    }
}
