package kr.moondeuk.api.league.repository;

import java.util.List;
import java.util.Optional;
import kr.moondeuk.api.league.domain.LeagueParticipant;
import org.springframework.stereotype.Repository;

@Repository
public class LeagueParticipantRepositoryImpl implements LeagueParticipantRepository {
    private final LeagueParticipantJpaRepository jpa;

    public LeagueParticipantRepositoryImpl(LeagueParticipantJpaRepository jpa) {
        this.jpa = jpa;
    }

    @Override
    public LeagueParticipant save(LeagueParticipant participant) {
        jpa.save(LeagueParticipantJpaEntity.from(participant));
        return participant;
    }

    @Override
    public Optional<LeagueParticipant> find(String leagueId, String memberId) {
        return jpa.findById(new LeagueParticipantId(leagueId, memberId)).map(LeagueParticipantJpaEntity::toParticipant);
    }

    @Override
    public Optional<LeagueParticipant> findForUpdate(String leagueId, String memberId) {
        return jpa.findForUpdate(leagueId, memberId).map(LeagueParticipantJpaEntity::toParticipant);
    }

    @Override
    public List<LeagueParticipant> findAll(String leagueId) {
        return jpa.findAllByLeagueIdOrderByJoinedAtAsc(leagueId).stream().map(LeagueParticipantJpaEntity::toParticipant).toList();
    }

    @Override
    public long count(String leagueId) {
        return jpa.countByLeagueId(leagueId);
    }

    @Override
    public boolean existsByNickname(String leagueId, String nickname) {
        return jpa.existsByLeagueIdAndNickname(leagueId, nickname);
    }

    @Override
    public void delete(String leagueId, String memberId) {
        jpa.deleteById(new LeagueParticipantId(leagueId, memberId));
    }
}
