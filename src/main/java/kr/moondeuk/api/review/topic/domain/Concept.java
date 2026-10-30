package kr.moondeuk.api.review.topic.domain;

import lombok.Getter;

import java.time.Instant;
import java.util.UUID;

// 주제 안에서 뽑은 개념 또는 암기 항목(DEV-626). name = 개념명·앞면, definition = 한 줄 정의·뒷면.
@Getter
public class Concept {

    String id;
    String topicId;
    String name;
    String definition;
    Instant createdAt;

    Concept(String id, String topicId, String name, String definition, Instant createdAt) {
        this.id = id;
        this.topicId = topicId;
        this.name = name;
        this.definition = definition;
        this.createdAt = createdAt;
    }

    public static Concept create(String topicId, String name, String definition, Instant now) {
        return new Concept(UUID.randomUUID().toString(), topicId, name, definition, now);
    }

    // 생성 파이프라인이 미리 정한 ID 로 만든다(DEV-627) — Topic.createWithId 와 같은 이유
    public static Concept createWithId(String id, String topicId, String name, String definition, Instant now) {
        return new Concept(id, topicId, name, definition, now);
    }

    public static Concept reconstitute(String id, String topicId, String name, String definition, Instant createdAt) {
        return new Concept(id, topicId, name, definition, createdAt);
    }
}
