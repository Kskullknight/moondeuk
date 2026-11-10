package kr.moondeuk.api.league.exception;

// 404 LEAGUE_INVITE_NOT_FOUND — 없는 초대 코드, 또는 취소·종료된 리그의 코드(리그 v3).
public class LeagueInviteNotFoundException extends RuntimeException {
    public LeagueInviteNotFoundException(String code) {
        super("초대 코드를 찾을 수 없습니다: " + code);
    }
}
