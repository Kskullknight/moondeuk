package kr.moondeuk.api.league.exception;

// 리그 기간이 잘못됨 — 종료일 < 시작일, 또는 시작일이 오늘 리그일보다 과거(스펙 §7.2, 400 LEAGUE_INVALID_PERIOD).
public class LeagueInvalidPeriodException extends RuntimeException {
    public LeagueInvalidPeriodException(String message) {
        super(message);
    }
}
