package kr.moondeuk.api.shared.infrastructure.queue;

// 작업 큐(DEV-694) — 생성 파이프라인 단계 사이를 잇는 메시지 큐의 최소 계약. 메시지 본문은 단위 ID 를 담은 JSON 문자열이고
// 진실(입력·결과·상태)은 DB 에 둔다. 전달은 최소 1회(중복·순서 뒤바뀜 가능)라 핸들러는 멱등이어야 한다.
// 구현: SqsTaskQueue(운영), InMemoryTaskQueue(테스트 — 수동 드레인).
public interface TaskQueue {

    // 큐 논리 이름(예: "concept")으로 발행한다. 실패하면 예외를 던진다 — 호출자는 커밋 뒤에 부르고, 유실은 sweeper 가 메운다
    void publish(String queue, String body);

    // 큐의 소비자를 등록한다. 큐마다 하나. 핸들러가 정상 반환하면 ACK(삭제), 예외를 던지면 재전달 대상이다
    void register(String queue, TaskHandler handler);

    // 큐에 남은 대략 메시지 수(대기 + 처리 중) — 정체 감시가 "큐에서 차례를 기다리는 단위"를 "메시지를 잃은 단위"와 가르는 데 쓴다(DEV-695)
    long backlog(String queue);
}
