package kr.moondeuk.api.league.exception;

// 403 LEAGUE_NOT_CREATOR — 개설자만 할 수 있는 일(리그 취소)을 다른 회원이 시도(리그 v3). 운영 리그는 회원 API 로 취소할 수 없다.
public class LeagueNotCreatorException extends RuntimeException {
    public LeagueNotCreatorException(String leagueId) {
        super("리그 개설자가 아닙니다: " + leagueId);
    }
}
