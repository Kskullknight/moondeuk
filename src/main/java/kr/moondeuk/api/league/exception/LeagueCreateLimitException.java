package kr.moondeuk.api.league.exception;

import lombok.Getter;

// 409 LEAGUE_CREATE_LIMIT — 내가 연 리그 중 PREPARING·UPCOMING·RUNNING 이 이미 상한(기본 3)개(리그 v3).
@Getter
public class LeagueCreateLimitException extends RuntimeException {
    private final int limit;

    public LeagueCreateLimitException(int limit) {
        super("동시에 열 수 있는 리그는 " + limit + "개입니다.");
        this.limit = limit;
    }
}
