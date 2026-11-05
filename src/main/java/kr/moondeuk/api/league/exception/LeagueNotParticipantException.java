package kr.moondeuk.api.league.exception;

// 403 LEAGUE_NOT_PARTICIPANT — 참가자만 큐·채점이 가능하다.
public class LeagueNotParticipantException extends RuntimeException {
    public LeagueNotParticipantException(String leagueId) {
        super("이 리그의 참가자가 아닙니다: " + leagueId);
    }
}
