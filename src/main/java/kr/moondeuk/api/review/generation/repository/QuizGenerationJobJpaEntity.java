package kr.moondeuk.api.review.generation.repository;

import jakarta.persistence.CollectionTable;
import jakarta.persistence.Column;
import jakarta.persistence.ElementCollection;
import jakarta.persistence.Embeddable;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.OrderColumn;
import jakarta.persistence.Table;
import kr.moondeuk.api.review.generation.domain.FolderNameOrigin;
import kr.moondeuk.api.review.generation.domain.GenerationSource;
import kr.moondeuk.api.review.generation.domain.QuizGenerationFailureCode;
import kr.moondeuk.api.review.generation.domain.QuizGenerationFileStatus;
import kr.moondeuk.api.review.generation.domain.QuizGenerationJob;
import kr.moondeuk.api.review.generation.domain.QuizGenerationMode;
import kr.moondeuk.api.review.generation.domain.QuizGenerationStatus;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

@Entity
@Table(name = "quiz_generation_job")
class QuizGenerationJobJpaEntity {

    @Id
    @Column(name = "job_id")
    String id;

    @Column(name = "member_id", nullable = false)
    String memberId;

    @Column(name = "folder_name", nullable = false, length = 1024)
    String folderName;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    QuizGenerationStatus status;

    @Column(nullable = false)
    int progress;

    @Column(name = "folder_id")
    String folderId;

    // V28 — 클라이언트 분기용 실패 사유 코드. 이전 실패 잡은 null.
    @Enumerated(EnumType.STRING)
    @Column(name = "failure_code", length = 40)
    QuizGenerationFailureCode failureCode;

    @Column(name = "error_message", length = 1024)
    String errorMessage;

    // V11(DEV-571) — 클라이언트가 선언한 업로드 출처(FILE·IMAGE). 이전 잡 행은 null → 도메인이 FILE로 해석.
    @Enumerated(EnumType.STRING)
    @Column(name = "source", length = 20)
    GenerationSource source;

    // V12(DEV-567) — 폴더명 출처(USER·AUTO). 이전 잡 행은 null → 도메인이 USER로 해석(AI 제목으로 덮어쓰지 않음).
    @Enumerated(EnumType.STRING)
    @Column(name = "name_origin", length = 20)
    FolderNameOrigin nameOrigin;

    // V23(DEV-634) — 잡 종류. DEFAULT 'GENERATE' 라 구 행도 값이 있으나 null 이면 도메인이 GENERATE 로 해석.
    @Enumerated(EnumType.STRING)
    @Column(name = "mode", nullable = false, length = 16)
    QuizGenerationMode mode;

    @Column(name = "target_folder_id", length = 36)
    String targetFolderId;

    @Column(name = "source_report_id", length = 36)
    String sourceReportId;

    // V27(DEV-694) — 실행 경로. DEFAULT 'ASYNC' 라 구 행도 값이 있다.
    @Enumerated(EnumType.STRING)
    @Column(name = "pipeline", nullable = false, length = 8)
    QuizGenerationJob.Pipeline pipeline = QuizGenerationJob.Pipeline.ASYNC;

    @Column(name = "created_at", nullable = false, updatable = false)
    Instant createdAt;

    @Column(name = "updated_at")
    Instant updatedAt;

    @ElementCollection(fetch = FetchType.EAGER)
    @CollectionTable(name = "quiz_generation_job_file", joinColumns = @JoinColumn(name = "job_id"))
    @OrderColumn(name = "file_order")
    private List<JobFileEmbeddable> files = new ArrayList<>();

    protected QuizGenerationJobJpaEntity() {
    }

    QuizGenerationJobJpaEntity(String id, String memberId, String folderName,
                               QuizGenerationStatus status, int progress, String folderId,
                               QuizGenerationFailureCode failureCode, String errorMessage, Instant createdAt,
                               List<JobFileEmbeddable> files, GenerationSource source,
                               FolderNameOrigin nameOrigin, QuizGenerationMode mode,
                               String targetFolderId, String sourceReportId) {
        this.id = id;
        this.memberId = memberId;
        this.folderName = folderName;
        this.status = status;
        this.progress = progress;
        this.folderId = folderId;
        this.failureCode = failureCode;
        this.errorMessage = errorMessage;
        this.createdAt = createdAt;
        this.updatedAt = createdAt;
        this.files = files != null ? files : new ArrayList<>();
        this.source = source;
        this.nameOrigin = nameOrigin;
        this.mode = mode != null ? mode : QuizGenerationMode.GENERATE;
        this.targetFolderId = targetFolderId;
        this.sourceReportId = sourceReportId;
    }

    static QuizGenerationJobJpaEntity from(QuizGenerationJob job) {
        List<JobFileEmbeddable> files = job.getFiles().stream()
                .map(JobFileEmbeddable::from)
                .collect(java.util.stream.Collectors.toCollection(ArrayList::new));
        QuizGenerationJobJpaEntity entity = new QuizGenerationJobJpaEntity(job.getId(), job.getMemberId(),
                job.getFolderName(), job.getStatus(), job.getProgress(), job.getFolderId(), job.getFailureCode(),
                job.getErrorMessage(), job.getCreatedAt(), files, job.getSource(), job.getNameOrigin(),
                job.getMode(), job.getTargetFolderId(), job.getSourceReportId());
        entity.pipeline = job.getPipeline();
        return entity;
    }

    QuizGenerationJob toQuizGenerationJob() {
        List<QuizGenerationJob.JobFile> domainFiles = files.stream()
                .map(JobFileEmbeddable::toDomain)
                .toList();
        return QuizGenerationJob.reconstitute(id, memberId, folderName,
                status, progress, folderId, failureCode, errorMessage, createdAt, domainFiles, source, nameOrigin,
                mode, targetFolderId, sourceReportId, pipeline);
    }

    /** 관리 엔티티를 도메인 상태로 in-place 업데이트한다. */
    void updateFrom(QuizGenerationJob job) {
        // 폴더명은 생성 완료 시 AI 제목으로 갱신될 수 있다(DEV-567).
        this.folderName = job.getFolderName();
        this.status = job.getStatus();
        this.progress = job.getProgress();
        this.folderId = job.getFolderId();
        this.failureCode = job.getFailureCode();
        this.errorMessage = job.getErrorMessage();
        this.pipeline = job.getPipeline();
        // Hibernate가 @OrderColumn ElementCollection을 관리하므로 in-place 교체: clear + addAll
        this.files.clear();
        job.getFiles().stream().map(JobFileEmbeddable::from).forEach(this.files::add);
        this.updatedAt = Instant.now();
    }

    @Embeddable
    static class JobFileEmbeddable {

        @Column(name = "file_id", nullable = false)
        private String fileId;

        @Column(name = "file_name", nullable = false, length = 1024)
        private String fileName;

        @Enumerated(EnumType.STRING)
        @Column(nullable = false, length = 20)
        private QuizGenerationFileStatus status;

        @Enumerated(EnumType.STRING)
        @Column(name = "failure_code", length = 40)
        private QuizGenerationFailureCode failureCode;

        @Column(name = "error_message", length = 1024)
        private String errorMessage;

        // 과금 시점 차감 스냅샷(2026-10 토큰 비례 개편, V16) — null 은 개편 전 행(종전 파일당 1크레딧).
        @Column(name = "credits")
        private Integer credits;

        protected JobFileEmbeddable() {
        }

        JobFileEmbeddable(String fileId, String fileName, QuizGenerationFileStatus status,
                          QuizGenerationFailureCode failureCode, String errorMessage, Integer credits) {
            this.fileId = fileId;
            this.fileName = fileName;
            this.status = status;
            this.failureCode = failureCode;
            this.errorMessage = errorMessage;
            this.credits = credits;
        }

        static JobFileEmbeddable from(QuizGenerationJob.JobFile f) {
            return new JobFileEmbeddable(f.getFileId(), f.getFileName(), f.getStatus(),
                    f.getFailureCode(), f.getErrorMessage(), f.getCredits());
        }

        QuizGenerationJob.JobFile toDomain() {
            return new QuizGenerationJob.JobFile(fileId, fileName, credits != null ? credits : 1,
                    status, failureCode, errorMessage);
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) return true;
            if (!(o instanceof JobFileEmbeddable that)) return false;
            return Objects.equals(fileId, that.fileId);
        }

        @Override
        public int hashCode() {
            return Objects.hash(fileId);
        }
    }
}
