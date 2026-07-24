package kr.moondeuk.api.connection.repository;

import kr.moondeuk.api.connection.domain.NotionOauthState;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.Optional;

@Repository
@RequiredArgsConstructor
public class NotionOauthStateRepositoryImpl implements NotionOauthStateRepository {

    private final NotionOauthStateJpaRepository jpaRepository;

    @Override
    public NotionOauthState save(NotionOauthState state) {
        jpaRepository.save(toEntity(state));
        return state;
    }

    @Override
    @Transactional
    public Optional<NotionOauthState> consume(String state) {
        Optional<NotionOauthStateJpaEntity> found = jpaRepository.findById(state);
        found.ifPresent(jpaRepository::delete);
        return found.map(NotionOauthStateRepositoryImpl::toDomain);
    }

    @Override
    @Transactional
    public void deleteAllExpired(Instant now) {
        jpaRepository.deleteAllByExpiresAtBefore(now);
    }

    private static NotionOauthStateJpaEntity toEntity(NotionOauthState s) {
        return new NotionOauthStateJpaEntity(s.getState(), s.getMemberId(), s.getExpiresAt());
    }

    private static NotionOauthState toDomain(NotionOauthStateJpaEntity e) {
        return NotionOauthState.reconstitute(e.state, e.memberId, e.expiresAt);
    }
}
