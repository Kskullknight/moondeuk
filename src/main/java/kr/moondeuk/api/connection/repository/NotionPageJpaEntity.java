package kr.moondeuk.api.connection.repository;

import jakarta.persistence.*;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;

import java.time.Instant;

// DB의 parent_id 컬럼·idx_notion_page_parent 인덱스는 매핑하지 않는다 — 평탄 목록 전환으로
// 코드에서 먼저 제거했고, 컬럼 DROP은 구 인스턴스 종료 확인 후 별도 마이그레이션으로 한다.
@Entity
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@Table(name = "notion_page", indexes = {
        @Index(name = "idx_notion_page_connection", columnList = "connection_id")
})
class NotionPageJpaEntity {
    @Id
    @Column(name = "id")
    String id;

    // notion_connection(id)을 가리키는 논리적 FK — DB에서 ON DELETE CASCADE로 함께 삭제된다
    @Column(name = "connection_id", nullable = false)
    String connectionId;

    @Column(name = "notion_page_id", nullable = false)
    String notionPageId;

    @Column(name = "title", nullable = false)
    String title;

    @Column(name = "created_at", nullable = false)
    Instant createdAt;

    NotionPageJpaEntity(String id, String connectionId, String notionPageId,
                        String title, Instant createdAt) {
        this.id = id;
        this.connectionId = connectionId;
        this.notionPageId = notionPageId;
        this.title = title;
        this.createdAt = createdAt;
    }
}
