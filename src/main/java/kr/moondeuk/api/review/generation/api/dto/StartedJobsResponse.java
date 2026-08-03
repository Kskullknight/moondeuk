package kr.moondeuk.api.review.generation.api.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import kr.moondeuk.api.review.generation.application.dto.StartedJob;
import kr.moondeuk.api.review.generation.domain.QuizGenerationStatus;

import java.util.List;

public record StartedJobsResponse(
        @Schema(description = "요청한 폴더별로 시작된 작업 목록")
        List<StartedJobResponse> jobs) {

    public record StartedJobResponse(
            @Schema(description = "폴더 이름")
            String folderName,
            @Schema(description = "생성된 작업 ID(상태 조회에 사용)")
            String jobId,
            @Schema(description = "작업 초기 상태")
            QuizGenerationStatus status) {
    }

    public static StartedJobsResponse from(List<StartedJob> jobs) {
        return new StartedJobsResponse(jobs.stream()
                .map(job -> new StartedJobResponse(job.folderName(), job.jobId(), job.status()))
                .toList());
    }
}
