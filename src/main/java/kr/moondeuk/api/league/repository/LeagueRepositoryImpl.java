package kr.moondeuk.api.league.repository;

import jakarta.persistence.EntityManager;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import kr.moondeuk.api.league.domain.League;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
public class LeagueRepositoryImpl implements LeagueRepository {
    private final LeagueJpaRepository jpa;
    private final EntityManager em;

    public LeagueRepositoryImpl(LeagueJpaRepository jpa, EntityManager em) {
        this.jpa = jpa;
        this.em = em;
    }

    @Override
    public League save(League league) {
        jpa.save(LeagueJpaEntity.from(league));
        return league;
    }

    @Override
    public Optional<League> findById(String leagueId) {
        return jpa.findById(leagueId).map(LeagueJpaEntity::toLeague);
    }

    @Override
    public List<League> findAllOrderByCreatedAtDesc() {
        return jpa.findAllByOrderByCreatedAtDesc().stream().map(LeagueJpaEntity::toLeague).toList();
    }

    @Override
    public List<League> findListable(Instant endedAfter) {
        return jpa.findListable(endedAfter).stream().map(LeagueJpaEntity::toLeague).toList();
    }

    @Override
    public List<League> findOpenByCreator(String memberId, Instant now) {
        return jpa.findOpenByCreator(memberId, now).stream().map(LeagueJpaEntity::toLeague).toList();
    }

    @Override
    public Optional<League> findByGenerationJobId(String generationJobId) {
        return jpa.findByGenerationJobId(generationJobId).map(LeagueJpaEntity::toLeague);
    }

    @Override
    public Optional<League> findByInviteCode(String inviteCode) {
        return jpa.findByInviteCode(inviteCode).map(LeagueJpaEntity::toLeague);
    }

    @Override
    public boolean existsByInviteCode(String inviteCode) {
        return jpa.existsByInviteCode(inviteCode);
    }

    // FK 없는 스키마라 자식 행을 직접 지운다. 네이티브로 — 엔티티 유무와 무관하게 리그 삭제가 완결되게.
    @Override
    @Transactional
    public void delete(String leagueId) {
        em.createNativeQuery("DELETE FROM league_attempt WHERE league_id = :id").setParameter("id", leagueId).executeUpdate();
        em.createNativeQuery("DELETE FROM league_import WHERE league_id = :id").setParameter("id", leagueId).executeUpdate();
        em.createNativeQuery("DELETE FROM league_participant WHERE league_id = :id").setParameter("id", leagueId).executeUpdate();
        jpa.deleteById(leagueId);
    }
}
