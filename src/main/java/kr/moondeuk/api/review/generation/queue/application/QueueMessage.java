package kr.moondeuk.api.review.generation.queue.application;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;

// 생성 파이프라인 큐 메시지(DEV-694) — 모든 큐가 같은 모양: 잡·파일과 처리 단위 ID(창·청크·묶음, 파일 단위 큐는 null).
// 입력·결과·상태는 DB 에 있고 메시지는 "이 단위를 처리해 봐" 라는 신호다 — 256KB 상한·재전달 시 최신 상태 사용.
public record QueueMessage(String jobId, String fileId, String unitId) {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    public static QueueMessage ofFile(String jobId, String fileId) {
        return new QueueMessage(jobId, fileId, null);
    }

    public String toJson() {
        try {
            return MAPPER.writeValueAsString(this);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("큐 메시지 직렬화 실패", e);
        }
    }

    public static QueueMessage fromJson(String json) {
        try {
            return MAPPER.readValue(json, QueueMessage.class);
        } catch (JsonProcessingException e) {
            throw new IllegalArgumentException("큐 메시지를 읽을 수 없음: " + json, e);
        }
    }
}
