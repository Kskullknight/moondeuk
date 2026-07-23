package kr.moondeuk.api.review.quiz.exception;

public class QuizNotFoundException extends RuntimeException {
    public QuizNotFoundException(String quizId) {
        super("퀴즈를 찾을 수 없습니다." + quizId);
    }
}
