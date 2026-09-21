package kr.moondeuk.api.push.repository;

import kr.moondeuk.api.push.domain.PushToken;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;

@Repository
public class PushTokenStoreImpl implements PushTokenStore {

    private final PushTokenJpaRepository jpa;

    public PushTokenStoreImpl(PushTokenJpaRepository jpa) {
        this.jpa = jpa;
    }

    @Override
    @Transactional
    public void upsert(PushToken token) {
        jpa.save(new PushTokenJpaEntity(
                token.token(), token.memberId(), token.platform(), token.kind(), Instant.now()));
    }

    @Override
    @Transactional
    public void deleteOwned(String memberId, String token) {
        jpa.deleteByTokenAndMemberId(token, memberId);
    }

    @Override
    @Transactional
    public void deleteAllByMemberId(String memberId) {
        jpa.deleteAllByMemberId(memberId);
    }

    @Override
    public List<PushToken> findAllByMemberId(String memberId) {
        return jpa.findAllByMemberId(memberId).stream()
                .map(e -> new PushToken(e.token, e.memberId, e.platform, e.kind))
                .toList();
    }
}
