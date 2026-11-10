package kr.moondeuk.api.league.exception;

// 409 LEAGUE_NOT_ENDED — 끝나지 않은 리그에서 퀴즈 가져가기(리그 v3).
public class LeagueNotEndedException extends RuntimeException {
    public LeagueNotEndedException(String leagueId) {
        super("아직 끝나지 않은 리그입니다: " + leagueId);
    }
}
