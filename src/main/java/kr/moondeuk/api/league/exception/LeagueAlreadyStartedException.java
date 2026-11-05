package kr.moondeuk.api.league.exception;

// 409 LEAGUE_ALREADY_STARTED — 시작 후 참가 시도(D6)·시작 후 삭제 시도(§7.2) 공용.
public class LeagueAlreadyStartedException extends RuntimeException {
    public LeagueAlreadyStartedException(String leagueId) {
        super("이미 시작한 리그입니다: " + leagueId);
    }
}
