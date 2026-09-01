package kr.moondeuk.api.review.reviewcard.repository;

// 퀴즈 보기 한 개 투영 — choiceIndex(@OrderColumn 값)로 정렬해 저장 순서를 보존한다(DEV-412).
public record QuizChoiceRow(String quizId, int choiceIndex, String choice) {
}
