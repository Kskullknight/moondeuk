package kr.moondeuk.api.league.exception;

// 409 LEAGUE_NICKNAME_TAKEN — 리그 안에서 닉네임은 유일(DB collation 이 대소문자를 구분하지 않는다).
public class LeagueNicknameTakenException extends RuntimeException {
    public LeagueNicknameTakenException(String nickname) {
        super("이미 사용 중인 닉네임입니다: " + nickname);
    }
}
