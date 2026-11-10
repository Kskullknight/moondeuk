package kr.moondeuk.api.league.exception;

// 409 LEAGUE_CREATOR_OWNS_ORIGINAL — 기존 문제집으로 연 리그의 개설자가 퀴즈 가져가기를 요청. 원본이 이미 내 문제집에 있다.
public class LeagueCreatorOwnsOriginalException extends RuntimeException {
    public LeagueCreatorOwnsOriginalException(String leagueId) {
        super("기존 문제집으로 연 리그의 개설자는 원본이 있어 가져갈 수 없습니다: " + leagueId);
    }
}
