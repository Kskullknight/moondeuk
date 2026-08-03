package kr.moondeuk.api.exam.exception;

public class QuestionAlreadyAnsweredException extends RuntimeException {
    public QuestionAlreadyAnsweredException(String quizId) {
        super("이미 답한 문항입니다: " + quizId);
    }
}
