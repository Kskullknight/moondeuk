package kr.moondeuk.api.league.exception;

// 404 LEAGUE_QUIZ_NOT_IN_LEAGUE — 리그 폴더의 활성 문항이 아니다(없는 id·삭제·비활성).
public class LeagueQuizNotInLeagueException extends RuntimeException {
    public LeagueQuizNotInLeagueException(String quizId) {
        super("리그 폴더에 없는 문항입니다: " + quizId);
    }
}
