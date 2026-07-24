package kr.moondeuk.api.review.generation.api.dto;

import io.swagger.v3.oas.annotations.media.Schema;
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
        @Schema(description = "실패 시 오류 메시지(그 외 null)")
        String errorMessage) {

    public static JobResponse from(QuizGenerationJob job) {
        return new JobResponse(job.getStatus(), job.getProgress(), job.getFolderId(),
                job.getFolderName(), job.failedFileNames(), job.getErrorMessage());
    }
}
