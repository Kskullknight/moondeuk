package kr.moondeuk.api.league.exception;

// 400 LEAGUE_INVALID_TITLE — 사용자 리그 제목이 trim 후 1~200자가 아님(리그 v3).
public class LeagueInvalidTitleException extends RuntimeException {
    public LeagueInvalidTitleException(String message) {
        super(message);
    }
}
