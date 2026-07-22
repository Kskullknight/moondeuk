package kr.moondeuk.api.review.api.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import kr.moondeuk.api.review.application.dto.StartedJob;
import kr.moondeuk.api.review.domain.QuizGenerationStatus;

import java.util.List;

public record StartedJobsResponse(
        @Schema(description = "요청한 페이지별로 시작된 작업 목록")
        List<StartedJobResponse> jobs) {

    public record StartedJobResponse(
            @Schema(description = "노션 페이지 ID")
            String notionPageId,
            @Schema(description = "생성된 작업 ID(상태 조회에 사용)")
            String jobId,
            @Schema(description = "작업 초기 상태")
            QuizGenerationStatus status) {
    }

    public static StartedJobsResponse from(List<StartedJob> jobs) {
        return new StartedJobsResponse(jobs.stream()
                .map(job -> new StartedJobResponse(job.notionPageId(), job.jobId(), job.status()))
                .toList());
    }
}
