package kr.moondeuk.api.league.exception;

// 409 LEAGUE_ALREADY_JOINED
public class LeagueAlreadyJoinedException extends RuntimeException {
    public LeagueAlreadyJoinedException(String leagueId) {
        super("이미 참가한 리그입니다: " + leagueId);
    }
}
