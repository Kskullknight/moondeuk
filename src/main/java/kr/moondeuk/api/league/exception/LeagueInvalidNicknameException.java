package kr.moondeuk.api.league.exception;

// 리그 닉네임 규칙 위반 — trim 후 1~30자(스펙 D7, 400 LEAGUE_INVALID_NICKNAME).
public class LeagueInvalidNicknameException extends RuntimeException {
    public LeagueInvalidNicknameException(String message) {
        super(message);
    }
}
