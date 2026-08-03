package kr.moondeuk.api.review.quiz.exception;

public class QuizFolderAccessDeniedException extends RuntimeException {
    public QuizFolderAccessDeniedException() {
        super("해당 퀴즈 폴더에 접근할 수 없습니다.");
    }
}
