package kr.moondeuk.api.review.topic.domain;

import lombok.Getter;

import java.time.Instant;
import java.util.UUID;

// 주제 = 문장 청킹으로 나눈 청크 하나(DEV-626). 원문(sourceText)을 그대로 가져 재생성 때 전사·청킹을 다시 하지 않는다.
// (folder_id, file_id, seq) 가 문서 안 순서다. FK 는 없고 폴더·파일은 논리 참조.
@Getter
public class Topic {

    String id;
    String folderId;
    String fileId;
    int seq;
    String title;
    String sourceText;
    KnowledgeType knowledgeType;
    Instant createdAt;

    Topic(String id, String folderId, String fileId, int seq, String title,
          String sourceText, KnowledgeType knowledgeType, Instant createdAt) {
        this.id = id;
        this.folderId = folderId;
        this.fileId = fileId;
        this.seq = seq;
        this.title = title;
        this.sourceText = sourceText;
        this.knowledgeType = knowledgeType;
        this.createdAt = createdAt;
    }

    public static Topic create(String folderId, String fileId, int seq, String title,
                               String sourceText, KnowledgeType knowledgeType, Instant now) {
        return new Topic(UUID.randomUUID().toString(), folderId, fileId, seq, title, sourceText, knowledgeType, now);
    }

    // 생성 파이프라인이 미리 정한 ID 로 만든다 — 퀴즈가 폴더와 함께 만들어지기 전에 topic_id 를 가리켜야 해서(DEV-627)
    public static Topic createWithId(String id, String folderId, String fileId, int seq, String title,
                                     String sourceText, KnowledgeType knowledgeType, Instant now) {
        return new Topic(id, folderId, fileId, seq, title, sourceText, knowledgeType, now);
    }

    public static Topic reconstitute(String id, String folderId, String fileId, int seq, String title,
                                     String sourceText, KnowledgeType knowledgeType, Instant createdAt) {
        return new Topic(id, folderId, fileId, seq, title, sourceText, knowledgeType, createdAt);
    }
}
