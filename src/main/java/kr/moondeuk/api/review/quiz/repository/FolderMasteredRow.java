package kr.moondeuk.api.review.quiz.repository;

// 폴더별 "완전히 기억한"(마지막 채점 EASY) 퀴즈 수 투영
public record FolderMasteredRow(String folderId, long masteredCount) {
}
