package kr.moondeuk.api.league.repository;

import java.util.List;
import java.util.Set;
import kr.moondeuk.api.league.domain.LeagueAttempt;
import kr.moondeuk.api.league.domain.LeagueRanking.ParticipantStats;

public interface LeagueAttemptRepository {
    // 내 진행: 푼 수·맞힌 수·총 풀이 시간(ms). 삭제·비활성 문항 기록은 세지 않는다(집계 stats 와 같은 기준).
    record Progress(long solved, long correct, long totalElapsedMs) {
        public static final Progress EMPTY = new Progress(0, 0, 0);
    }

    // INSERT IGNORE — PK(league_id, member_id, quiz_id) 충돌이면 false(이미 풀이). 동시 2건도 하나만 참.
    boolean insert(LeagueAttempt attempt);

    // 이 리그에서 회원이 푼 문항 id 전체(삭제·비활성 포함) — 남은 문제 = 폴더 활성 문항 − 이 집합.
    Set<String> findAttemptedQuizIds(String leagueId, String memberId);

    Progress progress(String leagueId, String memberId);

    // 참가자별 집계(참가순). 탈퇴 회원 제외, 삭제·비활성 문항 기록 제외. 기록 없는 참가자도 0 으로 포함.
    List<ParticipantStats> stats(String leagueId);
}
