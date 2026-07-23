package kr.moondeuk.api.review.generation.exception;

public class QuizGenerationJobNotFoundException extends RuntimeException {
    public QuizGenerationJobNotFoundException(String jobId) {
        super("존재하지 않는 생성 잡입니다: " + jobId);
    }
}
