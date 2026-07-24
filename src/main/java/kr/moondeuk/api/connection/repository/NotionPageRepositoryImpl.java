package kr.moondeuk.api.connection.repository;

import kr.moondeuk.api.connection.domain.NotionPage;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Optional;

@Repository
@RequiredArgsConstructor
public class NotionPageRepositoryImpl implements NotionPageRepository {

    private final NotionPageJpaRepository jpaRepository;

    @Override
    @Transactional
    public void replaceAllForConnection(String connectionId, List<NotionPage> pages) {
        jpaRepository.deleteAllByConnectionId(connectionId);
        jpaRepository.saveAll(pages.stream().map(NotionPageRepositoryImpl::toEntity).toList());
    }

    @Override
    public List<NotionPage> findAllByConnectionId(String connectionId) {
        return jpaRepository.findAllByConnectionId(connectionId).stream()
                .map(NotionPageRepositoryImpl::toDomain)
                .toList();
    }

    @Override
    public Optional<NotionPage> findByConnectionIdAndNotionPageId(String connectionId, String notionPageId) {
        return jpaRepository.findByConnectionIdAndNotionPageId(connectionId, notionPageId)
                .map(NotionPageRepositoryImpl::toDomain);
    }

    private static NotionPageJpaEntity toEntity(NotionPage p) {
        return new NotionPageJpaEntity(p.getId(), p.getConnectionId(), p.getNotionPageId(),
                p.getParentId(), p.getTitle(), p.getCreatedAt());
    }

    private static NotionPage toDomain(NotionPageJpaEntity e) {
        return NotionPage.reconstitute(e.id, e.connectionId, e.notionPageId,
                e.parentId, e.title, e.createdAt);
    }

    @Override
    @Transactional
    public void deleteAllForConnection(String connectionId) {
        jpaRepository.deleteAllByConnectionId(connectionId);
    }
}
