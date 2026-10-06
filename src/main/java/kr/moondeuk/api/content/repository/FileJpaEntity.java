package kr.moondeuk.api.content.repository;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import kr.moondeuk.api.content.domain.FileType;

import java.time.Instant;

@Entity
@Table(name = "file", uniqueConstraints = @UniqueConstraint(name = "uk_file_member_notion_page",
        columnNames = {"member_id", "notion_page_id"}))
public class FileJpaEntity {

    @Id
    @Column(name = "id")
    String id;

    @Column(name = "member_id", nullable = false)
    String memberId;

    @Column(name = "name", nullable = false, length = 1024)
    String name;

    @Enumerated(EnumType.STRING)
    @Column(name = "file_type", nullable = false, length = 20)
    FileType fileType;

    @Column(name = "file_size", nullable = false)
    long fileSize;

    @Column(name = "url", nullable = false, length = 1024)
    String url;

    @Column(name = "created_at", nullable = false, updatable = false)
    Instant createdAt;

    // 노션 유래 콘텐츠만 값 존재, 파일 직접 업로드는 NULL
    @Column(name = "notion_page_id")
    String notionPageId;

    // 퀴즈 생성 요청 때 잰 LLM 입력 토큰 수 — 측정 전·내용 갱신 후 NULL
    @Column(name = "llm_input_tokens")
    Integer llmInputTokens;

    protected FileJpaEntity() {
    }

    FileJpaEntity(String id, String memberId, String name, FileType fileType,
                  long fileSize, String url, Instant createdAt, String notionPageId, Integer llmInputTokens) {
        this.id = id;
        this.memberId = memberId;
        this.name = name;
        this.fileType = fileType;
        this.fileSize = fileSize;
        this.url = url;
        this.createdAt = createdAt;
        this.notionPageId = notionPageId;
        this.llmInputTokens = llmInputTokens;
    }

    public String getUrl() {
        return url;
    }

    public String getId() {
        return id;
    }
}
