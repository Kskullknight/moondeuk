package kr.moondeuk.api.review.quiz.exception;

// 생성 중 폴더 편집 거부(DEV-694) — 큐 경로가 문항을 붙이는 동안 폴더·문항을 고치면 워커가 붙인 문항이 지워질 수 있다.
// 409 FOLDER_GENERATING + jobId(앱은 그 잡의 진행률을 이어서 본다).
public class QuizFolderGeneratingException extends RuntimeException {

    private final String folderId;
    private final String jobId;

    public QuizFolderGeneratingException(String folderId, String jobId) {
        super("퀴즈를 만드는 중인 폴더는 생성이 끝난 뒤에 바꿀 수 있습니다.");
        this.folderId = folderId;
        this.jobId = jobId;
    }

    public String folderId() {
        return folderId;
    }

    public String jobId() {
        return jobId;
    }
}
