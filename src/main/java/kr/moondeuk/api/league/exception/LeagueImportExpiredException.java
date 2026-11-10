package kr.moondeuk.api.league.exception;

// 409 LEAGUE_IMPORT_EXPIRED — 종료 후 가져가기 기간(기본 30일)이 지남(리그 v3).
public class LeagueImportExpiredException extends RuntimeException {
    public LeagueImportExpiredException(String leagueId) {
        super("퀴즈 가져가기 기간이 지났습니다: " + leagueId);
    }
}
