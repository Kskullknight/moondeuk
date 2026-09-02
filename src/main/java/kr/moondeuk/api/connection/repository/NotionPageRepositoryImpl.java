package kr.moondeuk.api.connection.repository;

import kr.moondeuk.api.connection.domain.NotionPage;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;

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
        jpaRepository.saveAll(pages.stream().map(NotionPageJpaEntity::from).toList());
    }

    @Override
    public Page<NotionPage> findByConnectionId(String connectionId, int page, int size) {
        return jpaRepository.findAllByConnectionId(connectionId, PageRequest.of(page, size, LIST_ORDER))
                .map(NotionPageJpaEntity::toNotionPage);
    }

    @Override
    public Optional<NotionPage> findByConnectionIdAndNotionPageId(String connectionId, String notionPageId) {
        return jpaRepository.findByConnectionIdAndNotionPageId(connectionId, notionPageId)
                .map(NotionPageJpaEntity::toNotionPage);
    }

    @Override
    @Transactional
    public void deleteAllForConnection(String connectionId) {
        jpaRepository.deleteAllByConnectionId(connectionId);
    }

    @Override
    public Map<String, Long> countByConnectionIds(Collection<String> connectionIds) {
        if (connectionIds.isEmpty()) {
            return Map.of();
        }
        return jpaRepository.countByConnectionIdIn(connectionIds).stream()
                .collect(Collectors.toMap(
                        NotionPageJpaRepository.ConnectionPageCount::getConnectionId,
                        NotionPageJpaRepository.ConnectionPageCount::getPageCount));
    }
}
