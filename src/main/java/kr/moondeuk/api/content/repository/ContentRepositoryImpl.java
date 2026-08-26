package kr.moondeuk.api.content.repository;

import kr.moondeuk.api.content.domain.Content;
import kr.moondeuk.api.content.domain.FileType;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

@Repository
public class ContentRepositoryImpl implements ContentRepository {

    private final FileJpaRepository jpa;

    public ContentRepositoryImpl(FileJpaRepository jpa) {
        this.jpa = jpa;
    }

    @Override
    public Content save(Content content) {
        jpa.save(toEntity(content));
        return content;
    }

    @Override
    public Optional<Content> findById(String id) {
        return jpa.findById(id).map(ContentRepositoryImpl::toDomain);
    }

    @Override
    public Optional<Content> findByMemberIdAndNotionPageId(String memberId, String notionPageId) {
        return jpa.findByMemberIdAndNotionPageId(memberId, notionPageId).map(ContentRepositoryImpl::toDomain);
    }

    @Override
    public List<Content> findAllByMemberIdAndFileType(String memberId, FileType fileType) {
        return jpa.findAllByMemberIdAndFileTypeOrderByCreatedAtDesc(memberId, fileType).stream()
                .map(ContentRepositoryImpl::toDomain)
                .toList();
    }

    private static FileJpaEntity toEntity(Content content) {
        return new FileJpaEntity(content.getId(), content.getMemberId(), content.getName(),
                content.getFileType(), content.getFileSize(), content.getUrl(), content.getCreatedAt(),
                content.getNotionPageId());
    }

    private static Content toDomain(FileJpaEntity entity) {
        return Content.reconstitute(entity.id, entity.memberId, entity.name, entity.fileType,
                entity.fileSize, entity.url, entity.createdAt, entity.notionPageId);
    }
}
