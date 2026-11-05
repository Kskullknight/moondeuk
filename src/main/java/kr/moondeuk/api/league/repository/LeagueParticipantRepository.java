package kr.moondeuk.api.league.repository;

import java.util.List;
import java.util.Optional;
import kr.moondeuk.api.league.domain.LeagueParticipant;

public interface LeagueParticipantRepository {
    LeagueParticipant save(LeagueParticipant participant);

    Optional<LeagueParticipant> find(String leagueId, String memberId);

    // 참가자 행을 잠그고 읽는다(SELECT … FOR UPDATE) — 같은 회원의 동시 가져가기를 한 줄로 세운다. 트랜잭션 안에서만.
    Optional<LeagueParticipant> findForUpdate(String leagueId, String memberId);

    // 참가순
    List<LeagueParticipant> findAll(String leagueId);

    long count(String leagueId);

    boolean existsByNickname(String leagueId, String nickname);

    // 리그 나가기 — 참가 행만 지운다(풀이 기록이 없는 참가자만 나가므로 함께 지울 기록이 없다).
    void delete(String leagueId, String memberId);
}
