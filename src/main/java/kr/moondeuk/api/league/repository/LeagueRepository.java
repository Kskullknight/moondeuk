package kr.moondeuk.api.league.repository;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import kr.moondeuk.api.league.domain.League;

public interface LeagueRepository {
    League save(League league);

    Optional<League> findById(String leagueId);

    // Admin 목록 — 종료 포함 전체, 최신순
    List<League> findAllOrderByCreatedAtDesc();

    // 앱 목록 후보 — 취소 아님 && ends_at > endedAfter, starts_at asc. 노출 규칙(League.isListedFor)은 서비스가 적용한다.
    List<League> findListable(Instant endedAfter);

    // 동시 개설 제한 후보 — 내가 연 사용자 리그 중 취소 아님 && 종료 전
    List<League> findOpenByCreator(String memberId, Instant now);

    Optional<League> findByGenerationJobId(String generationJobId);

    // 초대 코드는 정규화(대문자)된 값으로 저장·조회한다
    Optional<League> findByInviteCode(String inviteCode);

    boolean existsByInviteCode(String inviteCode);

    // 리그 + 참가자 + 풀이 기록 삭제(시작 전 리그만 허용하는 건 서비스 책임)
    void delete(String leagueId);
}
