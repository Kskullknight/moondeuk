package kr.moondeuk.api.content.repository;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import kr.moondeuk.api.content.domain.ImageType;

import java.time.Instant;

@Entity
@Table(name = "notion_image", uniqueConstraints = @UniqueConstraint(name = "uk_notion_image_file_order",
        columnNames = {"file_id", "image_order"}))
public class NotionImageJpaEntity {

    @Id
    @Column(name = "id")
    String id;

    @Column(name = "file_id", nullable = false)
    String fileId;

    @Column(name = "image_order", nullable = false)
    int imageOrder;

    @Column(name = "object_key", nullable = false, length = 1024)
    String objectKey;

    @Column(name = "url", nullable = false, length = 1024)
    String url;

    @Enumerated(EnumType.STRING)
    @Column(name = "file_type", nullable = false, length = 20)
    ImageType fileType;

    @Column(name = "image_size", nullable = false)
    long imageSize;

    @Column(name = "downscaled", nullable = false)
    boolean downscaled;

    @Column(name = "created_at", nullable = false, updatable = false)
    Instant createdAt;

    protected NotionImageJpaEntity() {
    }

    NotionImageJpaEntity(String id, String fileId, int imageOrder, String objectKey,
                         String url, ImageType fileType, long imageSize, boolean downscaled, Instant createdAt) {
        this.id = id;
        this.fileId = fileId;
        this.imageOrder = imageOrder;
        this.objectKey = objectKey;
        this.url = url;
        this.fileType = fileType;
        this.imageSize = imageSize;
        this.downscaled = downscaled;
        this.createdAt = createdAt;
    }

    public String getUrl() {
        return url;
    }
}
