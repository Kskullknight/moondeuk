package kr.moondeuk.api.league.exception;

// 400 LEAGUE_INVALID_ELAPSED — elapsedMs 가 null 또는 0 미만. (상한 초과는 거부하지 않고 클램프한다)
public class LeagueInvalidElapsedException extends RuntimeException {
    public LeagueInvalidElapsedException(Long elapsedMs) {
        super("풀이 시간(elapsedMs)은 0 이상이어야 합니다: " + elapsedMs);
    }
}
