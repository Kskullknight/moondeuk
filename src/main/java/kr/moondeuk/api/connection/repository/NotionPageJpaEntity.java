package kr.moondeuk.api.connection.repository;

import jakarta.persistence.*;
import kr.moondeuk.api.connection.domain.NotionPage;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;

import java.time.Instant;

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

    static NotionPageJpaEntity from(NotionPage page) {
        return new NotionPageJpaEntity(
                page.getId(),
                page.getConnectionId(),
                page.getNotionPageId(),
                page.getTitle(),
                page.getCreatedAt()
        );
    }

    NotionPage toNotionPage() {
        return NotionPage.reconstitute(id, connectionId, notionPageId, title, createdAt);
    }
}
