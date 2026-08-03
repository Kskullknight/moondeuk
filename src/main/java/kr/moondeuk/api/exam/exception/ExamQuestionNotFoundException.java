package kr.moondeuk.api.exam.exception;

public class ExamQuestionNotFoundException extends RuntimeException {
    public ExamQuestionNotFoundException(String quizId) {
        super("모의고사 문항을 찾을 수 없습니다: " + quizId);
    }
}
