package kr.moondeuk.api.connection.infrastructure.persistence;

import kr.moondeuk.api.connection.domain.NotionPage;
import kr.moondeuk.api.connection.domain.repository.NotionPageRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Optional;

@Repository
@RequiredArgsConstructor
public class JpaNotionPageRepository implements NotionPageRepository {

    private final NotionPageJpaRepository jpaRepository;

    @Override
    @Transactional
    public void replaceAllForConnection(String connectionId, List<NotionPage> pages) {
        jpaRepository.deleteAllByConnectionId(connectionId);
        jpaRepository.saveAll(pages);
    }

    @Override
    public List<NotionPage> findAllByConnectionId(String connectionId) {
        return jpaRepository.findAllByConnectionId(connectionId);
    }

    @Override
    public Optional<NotionPage> findByConnectionIdAndNotionPageId(String connectionId, String notionPageId) {
        return jpaRepository.findByConnectionIdAndNotionPageId(connectionId, notionPageId);
    }

    @Override
    @Transactional
    public void deleteAllForConnection(String connectionId) {
        jpaRepository.deleteAllByConnectionId(connectionId);
    }
}
