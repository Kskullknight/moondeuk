package kr.moondeuk.api.shared.infrastructure.queue;

// 핸들러가 "일시 오류(DB 커넥션·벤더 429/5xx·타임아웃 등)라 곧 다시 해도 같은 결과"라고 알리는 신호(DEV-705).
// 러너는 실패 백오프(가시성을 30초×수신 횟수로 단축)를 하지 않고 큐 가시성(수 분)을 그대로 두어 재전달이 느리게 오게 한다 —
// 2분짜리 벤더 흔들림에 3회 수신을 다 써서 DLQ 로 가지 않게. 마지막 수신에도 던지면 SQS redrive 가 DLQ 로 옮긴다(운영자 redrive 가능).
// 영구 오류(파싱 불가·빈 자료 등)는 던지지 말고 DB 에 실패를 기록한 뒤 정상 반환해야 한다.
public class TransientTaskException extends RuntimeException {

    public TransientTaskException(String message, Throwable cause) {
        super(message, cause);
    }
}
