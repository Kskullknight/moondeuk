package kr.moondeuk.api.league.repository;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

interface LeagueJpaRepository extends JpaRepository<LeagueJpaEntity, String> {
    List<LeagueJpaEntity> findAllByOrderByCreatedAtDesc();

    // 앱 목록 후보 — 취소 아님 && ends_at > endedAfter(가져가기 기간 안 종료 리그 포함), 시작 오름차순
    @Query("SELECT l FROM LeagueJpaEntity l WHERE l.lifecycle <> 'CANCELED' AND l.endsAt > :endedAfter "
            + "ORDER BY l.startsAt ASC, l.createdAt ASC")
    List<LeagueJpaEntity> findListable(@Param("endedAfter") Instant endedAfter);

    // 동시 개설 제한 후보 — 내가 연 사용자 리그 중 취소 아님 && 종료 전
    @Query("SELECT l FROM LeagueJpaEntity l WHERE l.creatorMemberId = :memberId AND l.official = false "
            + "AND l.lifecycle <> 'CANCELED' AND l.endsAt > :now")
    List<LeagueJpaEntity> findOpenByCreator(@Param("memberId") String memberId, @Param("now") Instant now);

    Optional<LeagueJpaEntity> findByGenerationJobId(String generationJobId);

    Optional<LeagueJpaEntity> findByInviteCode(String inviteCode);

    boolean existsByInviteCode(String inviteCode);
}
