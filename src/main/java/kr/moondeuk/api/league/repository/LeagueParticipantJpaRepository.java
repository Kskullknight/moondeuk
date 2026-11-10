package kr.moondeuk.api.league.repository;

import jakarta.persistence.LockModeType;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

interface LeagueParticipantJpaRepository extends JpaRepository<LeagueParticipantJpaEntity, LeagueParticipantId> {
    List<LeagueParticipantJpaEntity> findAllByLeagueIdOrderByJoinedAtAsc(String leagueId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT p FROM LeagueParticipantJpaEntity p WHERE p.leagueId = :leagueId AND p.memberId = :memberId")
    Optional<LeagueParticipantJpaEntity> findForUpdate(@Param("leagueId") String leagueId, @Param("memberId") String memberId);

    long countByLeagueId(String leagueId);

    boolean existsByLeagueIdAndNickname(String leagueId, String nickname);
}
