package kr.moondeuk.api.review.generation.domain;

import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.AccessLevel;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

// 폴더 1개를 만드는 비동기 잡(DEV-248: 파일 여러 개 → 폴더 1개).
// progress 는 max(이전, ⌊95 × 파일 진행률 평균⌋) — 끝난 파일은 100 으로 치고, 100 은 폴더 저장(succeed)에서만 (DEV-655).
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class QuizGenerationJob {

    // 잡에 묶인 파일 하나의 진행 상태. fileName은 실패 목록 응답(failedFiles)용으로 스냅샷해 둔다.
    // credits 는 과금 시점의 토큰 비례 차감량 스냅샷(2026-10 개편) — 정산 환불이 이 값을 쓴다.
    // 토큰은 재측정으로 바뀔 수 있어 환불을 측정값으로 재계산하면 차감액과 어긋난다. V16 이전 행은 1(종전 파일당 1크레딧).
    @Getter
    public static class JobFile {
        private final String fileId;
        private final String fileName;
        private final int credits;
        private QuizGenerationFileStatus status;
        // 클라이언트 분기용 안정 식별자(errorMessage 는 표시용) — 실패 전엔 null. V28 이전 레거시 실패 행도 null.
        private QuizGenerationFailureCode failureCode;
        private String errorMessage;
        // 처리 중 파일 진행률(0–100, DEV-655) — 메모리 전용(DB 미저장). 끝난 파일은 상태로 100 을 대신한다.
        private int progress;

        public JobFile(String fileId, String fileName) {
            this(fileId, fileName, 1, QuizGenerationFileStatus.PENDING, null, null);
        }

        public JobFile(String fileId, String fileName, int credits) {
            this(fileId, fileName, credits, QuizGenerationFileStatus.PENDING, null, null);
        }

        public JobFile(String fileId, String fileName, QuizGenerationFileStatus status, String errorMessage) {
            this(fileId, fileName, 1, status, null, errorMessage);
        }

        public JobFile(String fileId, String fileName, QuizGenerationFileStatus status,
                       QuizGenerationFailureCode failureCode, String errorMessage) {
            this(fileId, fileName, 1, status, failureCode, errorMessage);
        }

        public JobFile(String fileId, String fileName, int credits, QuizGenerationFileStatus status,
                       QuizGenerationFailureCode failureCode, String errorMessage) {
            this.fileId = fileId;
            this.fileName = fileName;
            this.credits = credits;
            this.status = status;
            this.failureCode = failureCode;
            this.errorMessage = errorMessage;
        }
    }

    // 폴더 저장 전 잡 진행률 상한 — 남은 5 는 폴더·카드 저장 구간 (DEV-655)
    private static final int BEFORE_FOLDER_SAVED = 95;

    private String id;
    private String memberId;
    private String folderName;
    private QuizGenerationStatus status;
    private int progress;
    // succeed 직전 진행률 — 저장하지 않는다. succeed 뒤 롤백으로 fail 할 때 되돌릴 값
    private Integer progressBeforeSuccess;
    private String folderId;
    // 잡 전체 실패 사유 코드 — 파일 전량 실패면 파일 코드가 하나로 모일 때 그 코드, 폴더 단계 실패면 그 예외의 코드.
    private QuizGenerationFailureCode failureCode;
    private String errorMessage;
    private Instant createdAt;
    private List<JobFile> files;
    // 클라이언트가 선언한 업로드 출처(파일 계열). PostHog source_type 계측용(DEV-571) — 노션은 생성 시점에
    // 콘텐츠로 판정하므로 여기 담기지 않는다(기본 FILE).
    private GenerationSource source;
    // 폴더명 출처(DEV-567) — USER 는 AI 제목으로 덮어쓰지 않는다(수동 우선).
    private FolderNameOrigin nameOrigin;
    // 잡 종류(DEV-634) — 재생성 잡은 파일이 없고 대상 폴더·근거 리포트를 가리킨다. 구 행·일반 생성은 GENERATE, 둘은 null.
    private QuizGenerationMode mode;
    private String targetFolderId;
    private String sourceReportId;
    // 실행 경로(DEV-694) — ASYNC(기존 @Async 체인) | QUEUE(큐 워커, 폴더를 먼저 만들고 문항을 묶음마다 공개). 구 행·기본은 ASYNC.
    private Pipeline pipeline = Pipeline.ASYNC;

    public enum Pipeline { ASYNC, QUEUE }

    public static QuizGenerationJob start(String memberId, String folderName, List<JobFile> files) {
        return start(memberId, folderName, files, GenerationSource.FILE);
    }

    public static QuizGenerationJob start(String memberId, String folderName, List<JobFile> files,
                                          GenerationSource source) {
        return start(memberId, folderName, files, source, FolderNameOrigin.AUTO);
    }

    public static QuizGenerationJob start(String memberId, String folderName, List<JobFile> files,
                                          GenerationSource source, FolderNameOrigin nameOrigin) {
        QuizGenerationJob job = new QuizGenerationJob();
        job.id = UUID.randomUUID().toString();
        job.memberId = memberId;
        job.folderName = folderName;
        job.files = files;
        job.status = QuizGenerationStatus.PENDING;
        job.progress = 0;
        job.createdAt = Instant.now();
        job.source = source != null ? source : GenerationSource.FILE;
        job.nameOrigin = nameOrigin != null ? nameOrigin : FolderNameOrigin.AUTO;
        job.mode = QuizGenerationMode.GENERATE;
        return job;
    }

    // 약점 재생성 잡(DEV-634) — 파일 0건, 폴더명은 사용자 지정으로 간주(AI 제목 덮어쓰기 없음).
    public static QuizGenerationJob startRegeneration(String memberId, String folderName,
                                                      String targetFolderId, String sourceReportId) {
        QuizGenerationJob job = start(memberId, folderName, List.of(), GenerationSource.FILE, FolderNameOrigin.USER);
        job.mode = QuizGenerationMode.REGENERATE;
        job.targetFolderId = targetFolderId;
        job.sourceReportId = sourceReportId;
        return job;
    }

    public static QuizGenerationJob reconstitute(String id, String memberId, String folderName,
                                                 QuizGenerationStatus status, int progress, String folderId,
                                                 String errorMessage, Instant createdAt, List<JobFile> files) {
        return reconstitute(id, memberId, folderName, status, progress, folderId, null, errorMessage,
                createdAt, files, GenerationSource.FILE);
    }

    public static QuizGenerationJob reconstitute(String id, String memberId, String folderName,
                                                 QuizGenerationStatus status, int progress, String folderId,
                                                 QuizGenerationFailureCode failureCode, String errorMessage,
                                                 Instant createdAt, List<JobFile> files, GenerationSource source) {
        return reconstitute(id, memberId, folderName, status, progress, folderId, failureCode, errorMessage,
                createdAt, files, source, null);
    }

    public static QuizGenerationJob reconstitute(String id, String memberId, String folderName,
                                                 QuizGenerationStatus status, int progress, String folderId,
                                                 QuizGenerationFailureCode failureCode, String errorMessage,
                                                 Instant createdAt, List<JobFile> files, GenerationSource source,
                                                 FolderNameOrigin nameOrigin) {
        return reconstitute(id, memberId, folderName, status, progress, folderId, failureCode, errorMessage,
                createdAt, files, source, nameOrigin, QuizGenerationMode.GENERATE, null, null);
    }

    public static QuizGenerationJob reconstitute(String id, String memberId, String folderName,
                                                 QuizGenerationStatus status, int progress, String folderId,
                                                 QuizGenerationFailureCode failureCode, String errorMessage,
                                                 Instant createdAt, List<JobFile> files, GenerationSource source,
                                                 FolderNameOrigin nameOrigin,
                                                 QuizGenerationMode mode, String targetFolderId, String sourceReportId) {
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
        // V11 이전 잡 행은 source 컬럼이 null — 파일로 간주(계측 값 공백 방지).
        job.source = source != null ? source : GenerationSource.FILE;
        // V12 이전 잡 행은 name_origin 컬럼이 null — USER 로 간주해 AI 제목으로 덮어쓰지 않는다(보수적).
        job.nameOrigin = nameOrigin != null ? nameOrigin : FolderNameOrigin.USER;
        // V23 이전 잡 행은 mode 컬럼이 DEFAULT 'GENERATE' — null 방어만 한다.
        job.mode = mode != null ? mode : QuizGenerationMode.GENERATE;
        job.targetFolderId = targetFolderId;
        job.sourceReportId = sourceReportId;
        return job;
    }

    // 실행 경로까지 되살린다(DEV-694) — 저장소가 쓴다
    public static QuizGenerationJob reconstitute(String id, String memberId, String folderName,
                                                 QuizGenerationStatus status, int progress, String folderId,
                                                 QuizGenerationFailureCode failureCode, String errorMessage,
                                                 Instant createdAt, List<JobFile> files, GenerationSource source,
                                                 FolderNameOrigin nameOrigin,
                                                 QuizGenerationMode mode, String targetFolderId, String sourceReportId,
                                                 Pipeline pipeline) {
        QuizGenerationJob job = reconstitute(id, memberId, folderName, status, progress, folderId, failureCode,
                errorMessage, createdAt, files, source, nameOrigin, mode, targetFolderId, sourceReportId);
        job.pipeline = pipeline != null ? pipeline : Pipeline.ASYNC;
        return job;
    }

    public void run() {
        this.status = QuizGenerationStatus.RUNNING;
    }

    // 큐 워커 경로로 처리한다(DEV-694) — 잡 시작(런처)에서 run 과 함께 정한다
    public void useQueuePipeline() {
        this.pipeline = Pipeline.QUEUE;
    }

    // 큐 경로는 잡 시작 시 폴더를 먼저 만든다(DEV-694) — 상태·진행률은 그대로, 폴더 ID 만 진행 중 응답에 나간다.
    // 실패하면 fail() 이 지운다(폴더 ID 는 성공·진행 중 폴더에만이라는 계약). 기존 경로는 성공 때 succeed 로만 붙인다
    public void attachFolder(String folderId) {
        if (pipeline != Pipeline.QUEUE) {
            throw new IllegalStateException("진행 중 폴더는 큐 경로 잡에만 붙인다: " + id);
        }
        this.folderId = folderId;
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

    // 처리 중 파일의 진행률 신호(DEV-655) — 낮은 값·끝난 파일에 늦게 온 값은 잡 진행률을 바꾸지 않는다
    public void fileProgressed(String fileId, int percent) {
        JobFile file = fileOf(fileId);
        file.progress = Math.max(file.progress, Math.min(percent, 100));
        refreshProgress();
    }

    // 파일 없는 잡(재생성)의 진행률 — refreshProgress 는 files.size() 로 나누므로 쓰지 않는다. 후퇴·95 초과 없음.
    public void progressTo(int percent) {
        this.progress = Math.max(this.progress, Math.min(percent, BEFORE_FOLDER_SAVED));
    }

    public boolean isRegeneration() {
        return mode == QuizGenerationMode.REGENERATE;
    }

    private void refreshProgress() {
        long sum = files.stream()
                .mapToLong(f -> f.status != QuizGenerationFileStatus.PENDING ? 100 : f.progress).sum();
        this.progress = Math.max(this.progress, (int) (BEFORE_FOLDER_SAVED * sum / (100L * files.size())));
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

    // 잡 전체 선차감량(토큰 비례 크레딧 합) — 과금·취소·전량 환불의 기준.
    public int totalCredits() {
        return files.stream().mapToInt(JobFile::getCredits).sum();
    }

    // 정산 환불량 — 성공하지 못한 파일들의 차감 스냅샷 합(순비용 = 성공 파일분만).
    public int refundableCredits() {
        return files.stream().filter(f -> f.status != QuizGenerationFileStatus.SUCCEEDED)
                .mapToInt(JobFile::getCredits).sum();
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

    // AI 제목(DEV-567)을 폴더명으로 반영할 수 있는 잡 — 사용자가 이름을 지정하지 않은 경우만.
    public boolean isAutoNamed() {
        return nameOrigin == FolderNameOrigin.AUTO;
    }

    // AI 제목 적용 대상(DEV-567) — 자동 명명 + 이미지 소스만. 파일명·노션 제목 유래 이름은 그 자체로
    // 의미가 있어 일단 보존한다(2026-10-01 이미지 한정 결정, 전 소스 확대는 후속).
    public boolean shouldAutoTitle() {
        return isAutoNamed() && source == GenerationSource.IMAGE;
    }

    // 생성 완료 시 AI 제목으로 폴더명을 갱신한다(DEV-567) — 폴링 중인 클라이언트가 같은 이름을 본다.
    public void applyGeneratedTitle(String folderName) {
        this.folderName = folderName;
    }

    public void succeed(String folderId) {
        if (this.status != QuizGenerationStatus.SUCCEEDED) {
            this.progressBeforeSuccess = this.progress;
        }
        this.status = QuizGenerationStatus.SUCCEEDED;
        this.progress = 100;
        this.folderId = folderId;
    }

    public void fail(String errorMessage) {
        fail(QuizGenerationFailureCode.UNKNOWN, errorMessage);
    }

    // 메모리에서 succeed 한 뒤 커밋이 롤백돼 실패로 덮는 경우(재생성 교체 트랜잭션, DEV-634) — folderId 는 성공 시만이라는
    // API 계약대로 비우고, 진행률은 성공 직전 값으로 되돌린다.
    public void fail(QuizGenerationFailureCode code, String errorMessage) {
        if (this.status == QuizGenerationStatus.SUCCEEDED && progressBeforeSuccess != null) {
            this.progress = progressBeforeSuccess;
        }
        this.folderId = null;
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
