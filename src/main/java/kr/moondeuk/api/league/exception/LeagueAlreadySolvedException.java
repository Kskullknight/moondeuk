package kr.moondeuk.api.league.exception;

// 409 LEAGUE_ALREADY_SOLVED — 한 문제라도 푼 참가자는 리그를 나갈 수 없다(순위에 이미 반영됐다).
public class LeagueAlreadySolvedException extends RuntimeException {
    public LeagueAlreadySolvedException(String leagueId) {
        super("이미 푼 문제가 있어 리그를 나갈 수 없습니다: " + leagueId);
    }
}
