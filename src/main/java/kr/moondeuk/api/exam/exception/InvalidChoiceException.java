package kr.moondeuk.api.exam.exception;

public class InvalidChoiceException extends RuntimeException {
    public InvalidChoiceException(String quizId, String selectedChoice) {
        super("보기에 없는 선택지입니다: " + selectedChoice + " (문항: " + quizId + ")");
    }
}
