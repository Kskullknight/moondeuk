package kr.moondeuk.api.review.application.dto;

import kr.moondeuk.api.review.domain.QuizFolder;

// 폴더 목록용 요약 — masteredCount는 마지막 채점이 EASY인 퀴즈 수(진척도 분자)
public record FolderSummary(QuizFolder folder, long masteredCount) {
}
