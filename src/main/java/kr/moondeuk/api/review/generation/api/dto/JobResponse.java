package kr.moondeuk.api.review.generation.api.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import kr.moondeuk.api.review.generation.domain.QuizGenerationFailureCode;
import kr.moondeuk.api.review.generation.domain.QuizGenerationJob;
import kr.moondeuk.api.review.generation.domain.QuizGenerationStatus;

import java.util.List;

public record JobResponse(
        @Schema(description = "작업 상태(PENDING/RUNNING/SUCCEEDED/FAILED)")
        QuizGenerationStatus status,
        @Schema(description = "진척도(0~100)")
        int progress,
        @Schema(description = "성공 시 생성된 퀴즈 폴더 ID(진행 중이면 null)")
        String folderId,
        @Schema(description = "확정된 폴더 이름")
        String folderName,
        @Schema(description = "생성 실패한 파일 이름 목록")
        List<String> failedFiles,
        @Schema(description = "생성 실패한 파일별 상세(파일 이름·실패 사유 코드·실패 사유)")
        List<FailedFileDetail> failedFileDetails,
        @Schema(description = "실패 시 사유 코드(클라이언트 분기용, 그 외 null). 파일 사유가 갈리면 UNKNOWN — failedFileDetails 참조")
        QuizGenerationFailureCode failureCode,
        @Schema(description = "실패 시 오류 메시지(그 외 null). 전 파일이 같은 사유로 실패하면 그 사유가 담긴다")
        String errorMessage) {

    public record FailedFileDetail(
            @Schema(description = "실패한 파일 이름") String fileName,
            @Schema(description = "실패 사유 코드(클라이언트 분기용)") QuizGenerationFailureCode failureCode,
            @Schema(description = "실패 사유") String errorMessage) {

        static FailedFileDetail from(QuizGenerationJob.FailedFile failed) {
            return new FailedFileDetail(failed.fileName(), failed.failureCode(), failed.errorMessage());
        }
    }

    public static JobResponse from(QuizGenerationJob job) {
        return new JobResponse(job.getStatus(), job.getProgress(), job.getFolderId(),
                job.getFolderName(), job.failedFileNames(),
                job.failedFileDetails().stream().map(FailedFileDetail::from).toList(),
                job.getFailureCode(), job.getErrorMessage());
    }
}
