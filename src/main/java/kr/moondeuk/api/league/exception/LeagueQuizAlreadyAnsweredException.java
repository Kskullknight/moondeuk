package kr.moondeuk.api.league.exception;

// 409 LEAGUE_QUIZ_ALREADY_ANSWERED — 한 배정은 한 번만 풀 수 있다.
public class LeagueQuizAlreadyAnsweredException extends RuntimeException {
    public LeagueQuizAlreadyAnsweredException(String quizId) {
        super("이미 풀이한 리그 문항입니다: " + quizId);
    }
}
