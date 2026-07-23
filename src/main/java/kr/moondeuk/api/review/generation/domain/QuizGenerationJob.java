package kr.moondeuk.api.review.generation.domain;

import kr.moondeuk.api.review.quiz.domain.SourceType;

import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.time.Instant;
import java.util.UUID;

// 파일(콘텐츠) 1개 → 퀴즈 폴더 1개를 만드는 비동기 잡. 진행률은 0→30(로드)→80(LLM)→100.
// sourceReference는 content 도메인이 만든 fileId다.
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class QuizGenerationJob {

    private String id;
    private String memberId;
    private SourceType sourceType;
    private String sourceReference;
    private QuizGenerationStatus status;
    private int progress;
    private String folderId;
    private String errorMessage;
    private Instant createdAt;

    public static QuizGenerationJob start(String memberId, SourceType sourceType, String sourceReference) {
        QuizGenerationJob job = new QuizGenerationJob();
        job.id = UUID.randomUUID().toString();
        job.memberId = memberId;
        job.sourceType = sourceType;
        job.sourceReference = sourceReference;
        job.status = QuizGenerationStatus.PENDING;
        job.progress = 0;
        job.createdAt = Instant.now();
        return job;
    }

    public static QuizGenerationJob reconstitute(String id, String memberId, SourceType sourceType,
                                                 String sourceReference, QuizGenerationStatus status,
                                                 int progress, String folderId, String errorMessage,
                                                 Instant createdAt) {
        QuizGenerationJob job = new QuizGenerationJob();
        job.id = id;
        job.memberId = memberId;
        job.sourceType = sourceType;
        job.sourceReference = sourceReference;
        job.status = status;
        job.progress = progress;
        job.folderId = folderId;
        job.errorMessage = errorMessage;
        job.createdAt = createdAt;
        return job;
    }

    public void run() {
        this.status = QuizGenerationStatus.RUNNING;
    }

    public void updateProgress(int progress) {
        this.progress = progress;
    }

    public void succeed(String folderId) {
        this.status = QuizGenerationStatus.SUCCEEDED;
        this.progress = 100;
        this.folderId = folderId;
    }

    public void fail(String errorMessage) {
        this.status = QuizGenerationStatus.FAILED;
        this.errorMessage = errorMessage;
    }

    public boolean isOwnedBy(String memberId) {
        return this.memberId.equals(memberId);
    }

    public boolean isUnfinished() {
        return status == QuizGenerationStatus.PENDING || status == QuizGenerationStatus.RUNNING;
    }
}
