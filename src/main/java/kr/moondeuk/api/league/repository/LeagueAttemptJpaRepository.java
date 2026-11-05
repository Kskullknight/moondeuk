package kr.moondeuk.api.league.repository;

import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

interface LeagueAttemptJpaRepository extends JpaRepository<LeagueAttemptJpaEntity, LeagueAttemptId> {
    // 푼 문항 id 전체(삭제·비활성 여부 무관) — "남은 문제" 는 폴더 활성 문항에서 이 집합을 뺀다.
    @Query("SELECT a.quizId FROM LeagueAttemptJpaEntity a WHERE a.leagueId = :leagueId AND a.memberId = :memberId")
    List<String> findQuizIds(@Param("leagueId") String leagueId, @Param("memberId") String memberId);
}
