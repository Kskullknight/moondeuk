package kr.moondeuk.api.connection.repository;

import kr.moondeuk.api.connection.domain.NotionPage;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Optional;

@Repository
@RequiredArgsConstructor
public class NotionPageRepositoryImpl implements NotionPageRepository {

    // 제목이 같아도 노션 ID로 순서가 고정되어야 offset 페이지 경계가 흔들리지 않는다
    private static final Sort LIST_ORDER = Sort.by(Sort.Order.asc("title"), Sort.Order.asc("notionPageId"));

    private final NotionPageJpaRepository jpaRepository;

    @Override
    @Transactional
    public void replaceAllForConnection(String connectionId, List<NotionPage> pages) {
        jpaRepository.deleteAllByConnectionId(connectionId);
        jpaRepository.saveAll(pages.stream().map(NotionPageRepositoryImpl::toEntity).toList());
    }

    @Override
    public Page<NotionPage> findByConnectionId(String connectionId, int page, int size) {
        return jpaRepository.findAllByConnectionId(connectionId, PageRequest.of(page, size, LIST_ORDER))
                .map(NotionPageRepositoryImpl::toDomain);
    }

    @Override
    public Optional<NotionPage> findByConnectionIdAndNotionPageId(String connectionId, String notionPageId) {
        return jpaRepository.findByConnectionIdAndNotionPageId(connectionId, notionPageId)
                .map(NotionPageRepositoryImpl::toDomain);
    }

    private static NotionPageJpaEntity toEntity(NotionPage p) {
        return new NotionPageJpaEntity(p.getId(), p.getConnectionId(), p.getNotionPageId(),
                p.getTitle(), p.getCreatedAt());
    }

    private static NotionPage toDomain(NotionPageJpaEntity e) {
        return NotionPage.reconstitute(e.id, e.connectionId, e.notionPageId,
                e.title, e.createdAt);
    }

    @Override
    @Transactional
    public void deleteAllForConnection(String connectionId) {
        jpaRepository.deleteAllByConnectionId(connectionId);
    }
}
