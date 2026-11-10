package kr.moondeuk.api.league.exception;

// 404 LEAGUE_NOT_FOUND
public class LeagueNotFoundException extends RuntimeException {
    public LeagueNotFoundException(String leagueId) {
        super("리그를 찾을 수 없습니다: " + leagueId);
    }
}
