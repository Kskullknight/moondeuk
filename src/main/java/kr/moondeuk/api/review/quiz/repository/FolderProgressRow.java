package kr.moondeuk.api.review.quiz.repository;

// 폴더별 진척도 분자(부분 점수 합) 투영 — Σ min(max_stability / 7, 1). 분모(quizCount)는 서비스가 나눈다.
public record FolderProgressRow(String folderId, double progressSum) {
}
