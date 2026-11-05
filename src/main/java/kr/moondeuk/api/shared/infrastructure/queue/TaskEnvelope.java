package kr.moondeuk.api.shared.infrastructure.queue;

// 전달된 메시지 하나(DEV-694). messageId 는 재전달돼도 같고, receiveCount 는 이번 전달까지 받은 횟수(첫 수신 1).
public record TaskEnvelope(String queue, String messageId, String body, int receiveCount) {
}
