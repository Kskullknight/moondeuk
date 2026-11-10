package kr.moondeuk.api.review.generation.queue.application;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;

// 생성 파이프라인 큐 메시지(DEV-694) — 모든 큐가 같은 모양: 잡·파일과 처리 단위 ID(창·청크·묶음, 파일 단위 큐는 null).
// 입력·결과·상태는 DB 에 있고 메시지는 "이 단위를 처리해 봐" 라는 신호다 — 256KB 상한·재전달 시 최신 상태 사용.
// 호환(DEV-705) — 배포 구간엔 구·신 태스크가 같은 큐를 소비한다. 필드는 "추가만" 하고(모르는 필드는 무시), 뜻이 바뀌면 VERSION 을 올린다.
// version 이 없는 메시지(DEV-705 이전 발행분)는 1 로 본다. 이 태스크보다 큰 version 은 supported()=false — 등록기가 ACK 없이 반납한다.
public record QueueMessage(String jobId, String fileId, String unitId, int version) {

    public static final int VERSION = 1;

    private static final ObjectMapper MAPPER = new ObjectMapper()
            .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);

    @JsonCreator
    public QueueMessage {
        if (version < 1) {
            version = VERSION;
        }
    }

    public QueueMessage(String jobId, String fileId, String unitId) {
        this(jobId, fileId, unitId, VERSION);
    }

    public static QueueMessage ofFile(String jobId, String fileId) {
        return new QueueMessage(jobId, fileId, null);
    }

    // 이 태스크가 처리할 수 있는 버전인지 — 더 큰 버전은 새 태스크에 넘긴다
    public boolean supported() {
        return version <= VERSION;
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
