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
        // 클라이언트 분기용 안정 식별자(errorMessage 는 표시용) — 실패 전엔 null. V28 이전 레거시 실패 행도 null.
        private QuizGenerationFailureCode failureCode;
        private String errorMessage;

        public JobFile(String fileId, String fileName) {
            this(fileId, fileName, QuizGenerationFileStatus.PENDING, null, null);
        }

        public JobFile(String fileId, String fileName, QuizGenerationFileStatus status, String errorMessage) {
            this(fileId, fileName, status, null, errorMessage);
        }

        public JobFile(String fileId, String fileName, QuizGenerationFileStatus status,
                       QuizGenerationFailureCode failureCode, String errorMessage) {
            this.fileId = fileId;
            this.fileName = fileName;
            this.status = status;
            this.failureCode = failureCode;
            this.errorMessage = errorMessage;
        }
    }

    private String id;
    private String memberId;
    private String folderName;
    private QuizGenerationStatus status;
    private int progress;
    private String folderId;
    // 잡 전체 실패 사유 코드 — 파일 전량 실패면 파일 코드가 하나로 모일 때 그 코드, 폴더 단계 실패면 그 예외의 코드.
    private QuizGenerationFailureCode failureCode;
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
        return reconstitute(id, memberId, folderName, status, progress, folderId, null, errorMessage,
                createdAt, files, chargeMethod);
    }

    public static QuizGenerationJob reconstitute(String id, String memberId, String folderName,
                                                 QuizGenerationStatus status, int progress, String folderId,
                                                 QuizGenerationFailureCode failureCode, String errorMessage,
                                                 Instant createdAt, List<JobFile> files,
                                                 ChargeMethod chargeMethod) {
        QuizGenerationJob job = new QuizGenerationJob();
        job.id = id;
        job.memberId = memberId;
        job.folderName = folderName;
        job.status = status;
        job.progress = progress;
        job.folderId = folderId;
        job.failureCode = failureCode;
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
        fileFailed(fileId, QuizGenerationFailureCode.UNKNOWN, message);
    }

    public void fileFailed(String fileId, QuizGenerationFailureCode code, String message) {
        JobFile file = fileOf(fileId);
        file.status = QuizGenerationFileStatus.FAILED;
        file.failureCode = code;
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

    // 잡 상태 API 응답용 실패 상세 — 파일명·사유 코드·사유 문구 스냅샷.
    public record FailedFile(String fileName, QuizGenerationFailureCode failureCode, String errorMessage) {
        // 코드 없는 구 시그니처 — fileFailed(fileId, message) 와 짝(UNKNOWN).
        public FailedFile(String fileName, String errorMessage) {
            this(fileName, QuizGenerationFailureCode.UNKNOWN, errorMessage);
        }
    }

    public List<FailedFile> failedFileDetails() {
        return files.stream().filter(f -> f.status == QuizGenerationFileStatus.FAILED)
                .map(f -> new FailedFile(f.fileName, f.failureCode, f.errorMessage)).toList();
    }

    /**
     * 전 파일 실패 시 잡 전체 코드 — 파일 코드가 한 종류로 모이면 그 코드, 갈리면 {@link QuizGenerationFailureCode#UNKNOWN}
     * (클라이언트는 그때 {@code failedFileDetails} 를 본다).
     */
    public QuizGenerationFailureCode overallFailureCode() {
        List<QuizGenerationFailureCode> distinct = files.stream()
                .filter(f -> f.status == QuizGenerationFileStatus.FAILED)
                .map(f -> f.failureCode == null ? QuizGenerationFailureCode.UNKNOWN : f.failureCode)
                .distinct().toList();
        return distinct.size() == 1 ? distinct.get(0) : QuizGenerationFailureCode.UNKNOWN;
    }

    public void succeed(String folderId) {
        this.status = QuizGenerationStatus.SUCCEEDED;
        this.progress = 100;
        this.folderId = folderId;
    }

    public void fail(String errorMessage) {
        fail(QuizGenerationFailureCode.UNKNOWN, errorMessage);
    }

    public void fail(QuizGenerationFailureCode code, String errorMessage) {
        this.status = QuizGenerationStatus.FAILED;
        this.failureCode = code;
        this.errorMessage = errorMessage;
    }

    public boolean isOwnedBy(String memberId) {
        return this.memberId.equals(memberId);
    }

    public boolean isUnfinished() {
        return status == QuizGenerationStatus.PENDING || status == QuizGenerationStatus.RUNNING;
    }
}
