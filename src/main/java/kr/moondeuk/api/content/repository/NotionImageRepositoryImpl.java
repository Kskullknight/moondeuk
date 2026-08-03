package kr.moondeuk.api.content.repository;

import kr.moondeuk.api.content.domain.NotionImage;
import org.springframework.stereotype.Repository;

import java.util.List;

@Repository
public class NotionImageRepositoryImpl implements NotionImageRepository {

    private final NotionImageJpaRepository jpa;

    public NotionImageRepositoryImpl(NotionImageJpaRepository jpa) {
        this.jpa = jpa;
    }

    @Override
    public List<NotionImage> findAllByFileIdOrderByImageOrderAsc(String fileId) {
        return jpa.findAllByFileIdOrderByImageOrderAsc(fileId).stream()
                .map(NotionImageRepositoryImpl::toDomain)
                .toList();
    }

    @Override
    public void saveAll(List<NotionImage> images) {
        jpa.saveAll(images.stream().map(NotionImageRepositoryImpl::toEntity).toList());
    }

    @Override
    public void deleteByFileId(String fileId) {
        jpa.deleteAllByFileIdInBulk(fileId);
    }

    private static NotionImageJpaEntity toEntity(NotionImage image) {
        return new NotionImageJpaEntity(image.getId(), image.getFileId(), image.getImageOrder(),
                image.getObjectKey(), image.getUrl(), image.getImageType(), image.getImageSize(),
                image.isDownscaled(), image.getCreatedAt());
    }

    private static NotionImage toDomain(NotionImageJpaEntity entity) {
        return NotionImage.reconstitute(entity.id, entity.fileId, entity.imageOrder, entity.objectKey,
                entity.url, entity.fileType, entity.imageSize, entity.downscaled, entity.createdAt);
    }
}
