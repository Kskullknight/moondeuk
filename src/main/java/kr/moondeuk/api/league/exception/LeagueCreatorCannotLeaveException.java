package kr.moondeuk.api.league.exception;

// 409 LEAGUE_CREATOR_CANNOT_LEAVE — 개설자는 리그를 나갈 수 없다(시작 전엔 리그 취소를 쓴다).
public class LeagueCreatorCannotLeaveException extends RuntimeException {
    public LeagueCreatorCannotLeaveException(String leagueId) {
        super("리그 개설자는 나갈 수 없습니다: " + leagueId);
    }
}
