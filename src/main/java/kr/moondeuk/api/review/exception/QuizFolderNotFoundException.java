package kr.moondeuk.api.review.exception;

public class QuizFolderNotFoundException extends RuntimeException {
    public QuizFolderNotFoundException(String folderId) {
        super("퀴즈 폴더를 찾을 수 없습니다: " + folderId);
    }
}
