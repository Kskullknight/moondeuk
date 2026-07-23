package kr.moondeuk.api.review.generation.application.dto;

import kr.moondeuk.api.review.generation.domain.QuizGenerationStatus;

public record StartedJob(String fileId, String jobId, QuizGenerationStatus status) {
}
