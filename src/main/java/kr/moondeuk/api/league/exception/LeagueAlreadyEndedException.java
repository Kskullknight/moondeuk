package kr.moondeuk.api.league.exception;

// 409 LEAGUE_ALREADY_ENDED — 종료된 리그에서는 나갈 수 없다(순위가 확정됐다).
public class LeagueAlreadyEndedException extends RuntimeException {
    public LeagueAlreadyEndedException(String leagueId) {
        super("이미 종료된 리그입니다: " + leagueId);
    }
}
