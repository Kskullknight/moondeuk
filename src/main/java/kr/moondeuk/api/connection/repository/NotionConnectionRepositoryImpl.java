package kr.moondeuk.api.connection.repository;

import kr.moondeuk.api.connection.domain.NotionConnection;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Optional;

@Repository
@RequiredArgsConstructor
public class NotionConnectionRepositoryImpl implements NotionConnectionRepository {

    private final NotionConnectionJpaRepository jpaRepository;

    @Override
    public NotionConnection save(NotionConnection connection) {
        jpaRepository.save(toEntity(connection));
        return connection;
    }

    @Override
    public Optional<NotionConnection> findById(String connectionId) {
        return jpaRepository.findById(connectionId).map(NotionConnectionRepositoryImpl::toDomain);
    }

    @Override
    public Optional<NotionConnection> findByMemberIdAndWorkspaceId(String memberId, String workspaceId) {
        return jpaRepository.findByMemberIdAndWorkspaceId(memberId, workspaceId)
                .map(NotionConnectionRepositoryImpl::toDomain);
    }

    @Override
    public List<NotionConnection> findAllByMemberId(String memberId) {
        return jpaRepository.findAllByMemberId(memberId).stream()
                .map(NotionConnectionRepositoryImpl::toDomain)
                .toList();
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
        jpaRepository.deleteById(connection.getId());
    }

    private static NotionConnectionJpaEntity toEntity(NotionConnection c) {
        return new NotionConnectionJpaEntity(c.getId(), c.getMemberId(), c.getWorkspaceId(),
                c.getWorkspaceName(), c.getBotId(), c.getAccessToken(),
                c.getSyncStatus(), c.getLastSyncedAt(), c.getCreatedAt());
    }

    private static NotionConnection toDomain(NotionConnectionJpaEntity e) {
        return NotionConnection.reconstitute(e.id, e.memberId, e.workspaceId, e.workspaceName,
                e.botId, e.accessToken, e.syncStatus, e.lastSyncedAt, e.createdAt);
    }
}
