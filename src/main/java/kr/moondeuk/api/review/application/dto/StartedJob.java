package kr.moondeuk.api.review.application.dto;

import kr.moondeuk.api.review.domain.QuizGenerationStatus;

public record StartedJob(String notionPageId, String jobId, QuizGenerationStatus status) {
}
