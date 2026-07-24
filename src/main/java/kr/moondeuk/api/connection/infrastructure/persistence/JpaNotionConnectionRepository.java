package kr.moondeuk.api.connection.infrastructure.persistence;

import kr.moondeuk.api.connection.domain.NotionConnection;
import kr.moondeuk.api.connection.domain.repository.NotionConnectionRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Optional;

@Repository
@RequiredArgsConstructor
public class JpaNotionConnectionRepository implements NotionConnectionRepository {

    private final NotionConnectionJpaRepository jpaRepository;

    @Override
    public NotionConnection save(NotionConnection connection) {
        return jpaRepository.save(connection);
    }

    @Override
    public Optional<NotionConnection> findById(String connectionId) {
        return jpaRepository.findById(connectionId);
    }

    @Override
    public Optional<NotionConnection> findByMemberIdAndWorkspaceId(String memberId, String workspaceId) {
        return jpaRepository.findByMemberIdAndWorkspaceId(memberId, workspaceId);
    }

    @Override
    public List<NotionConnection> findAllByMemberId(String memberId) {
        return jpaRepository.findAllByMemberId(memberId);
    }

    @Override
    @Transactional
    public int markSyncing(String connectionId) {
        return jpaRepository.markSyncing(connectionId);
    }

    @Override
    @Transactional
    public int markAllSyncingAsFailed() {
        return jpaRepository.markAllSyncingAsFailed();
    }

    @Override
    public void delete(NotionConnection connection) {
        jpaRepository.delete(connection);
    }
}
