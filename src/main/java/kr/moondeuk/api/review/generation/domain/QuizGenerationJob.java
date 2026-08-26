package kr.moondeuk.api.review.generation.domain;

import kr.moondeuk.api.billing.domain.ChargeMethod;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.AccessLevel;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

// 폴더 1개를 만드는 비동기 잡(DEV-248: 파일 여러 개 → 폴더 1개). progress는 처리(성공+실패) 파일 수 기반.
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class QuizGenerationJob {

    // 잡에 묶인 파일 하나의 진행 상태. fileName은 실패 목록 응답(failedFiles)용으로 스냅샷해 둔다.
    @Getter
    public static class JobFile {
        private final String fileId;
        private final String fileName;
        private QuizGenerationFileStatus status;
        private String errorMessage;

        public JobFile(String fileId, String fileName) {
            this(fileId, fileName, QuizGenerationFileStatus.PENDING, null);
        }

        public JobFile(String fileId, String fileName, QuizGenerationFileStatus status, String errorMessage) {
            this.fileId = fileId;
            this.fileName = fileName;
            this.status = status;
            this.errorMessage = errorMessage;
        }
    }

    private String id;
    private String memberId;
    private String folderName;
    private QuizGenerationStatus status;
    private int progress;
    private String folderId;
    private String errorMessage;
    private Instant createdAt;
    private List<JobFile> files;
    // 잡 시작 시점의 과금 방식 스냅샷 — 잡 진행 중 구독 상태가 바뀌어도 정산은 이 값을 따른다.
    // null은 이 배포 이전에 생성된 레거시 잡 — 종전 쿼터 방식으로 정산한다.
    private ChargeMethod chargeMethod;

    public static QuizGenerationJob start(String memberId, String folderName, List<JobFile> files,
                                          ChargeMethod chargeMethod) {
        QuizGenerationJob job = new QuizGenerationJob();
        job.id = UUID.randomUUID().toString();
        job.memberId = memberId;
        job.folderName = folderName;
        job.files = files;
        job.status = QuizGenerationStatus.PENDING;
        job.progress = 0;
        job.createdAt = Instant.now();
        job.chargeMethod = chargeMethod;
        return job;
    }

    public static QuizGenerationJob reconstitute(String id, String memberId, String folderName,
                                                 QuizGenerationStatus status, int progress, String folderId,
                                                 String errorMessage, Instant createdAt, List<JobFile> files,
                                                 ChargeMethod chargeMethod) {
        QuizGenerationJob job = new QuizGenerationJob();
        job.id = id;
        job.memberId = memberId;
        job.folderName = folderName;
        job.status = status;
        job.progress = progress;
        job.folderId = folderId;
        job.errorMessage = errorMessage;
        job.createdAt = createdAt;
        job.files = files;
        job.chargeMethod = chargeMethod;
        return job;
    }

    public void run() {
        this.status = QuizGenerationStatus.RUNNING;
    }

    public void fileSucceeded(String fileId) {
        fileOf(fileId).status = QuizGenerationFileStatus.SUCCEEDED;
        refreshProgress();
    }

    public void fileFailed(String fileId, String message) {
        JobFile file = fileOf(fileId);
        file.status = QuizGenerationFileStatus.FAILED;
        file.errorMessage = message;
        refreshProgress();
    }

    private JobFile fileOf(String fileId) {
        return files.stream()
                .filter(f -> f.fileId.equals(fileId))
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException("파일을 찾을 수 없습니다: " + fileId));
    }

    private void refreshProgress() {
        long processed = files.stream()
                .filter(f -> f.status != QuizGenerationFileStatus.PENDING).count();
        this.progress = (int) (processed * 100 / files.size());
    }

    public boolean hasAnySucceededFile() {
        return files.stream().anyMatch(f -> f.status == QuizGenerationFileStatus.SUCCEEDED);
    }

    public List<String> succeededFileIds() {
        return files.stream().filter(f -> f.status == QuizGenerationFileStatus.SUCCEEDED)
                .map(JobFile::getFileId).toList();
    }

    public List<String> failedFileNames() {
        return files.stream().filter(f -> f.status == QuizGenerationFileStatus.FAILED)
                .map(JobFile::getFileName).toList();
    }

    // 잡 상태 API 응답용 실패 상세 — 파일명과 실패 사유 스냅샷.
    public record FailedFile(String fileName, String errorMessage) {
    }

    public List<FailedFile> failedFileDetails() {
        return files.stream().filter(f -> f.status == QuizGenerationFileStatus.FAILED)
                .map(f -> new FailedFile(f.fileName, f.errorMessage)).toList();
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
