package kr.moondeuk.api.league.exception;

// 409 LEAGUE_NOT_RUNNING — 진행 중이 아닌 리그에 대한 배정·풀이.
public class LeagueNotRunningException extends RuntimeException {
    public LeagueNotRunningException(String leagueId) {
        super("진행 중인 리그가 아닙니다: " + leagueId);
    }
}
