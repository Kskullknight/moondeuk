package kr.moondeuk.api.review.quiz.application.dto;

import kr.moondeuk.api.review.quiz.domain.QuizFolder;

// 폴더 목록용 요약 — progressSum 은 Σ min(max_stability / 7, 1) (진척도 분자, DEV-412 정의는 FolderProgress)
public record FolderSummary(QuizFolder folder, double progressSum) {
}
