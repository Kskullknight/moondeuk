package kr.moondeuk.api.review.reviewcard.repository;

import java.util.Optional;

// quizId로 소유자·활성/삭제 상태를 조회하는 읽기 포트. 퀴즈 자체가 없으면 empty.
public interface QuizReviewAccessReader {

    Optional<QuizReviewAccess> findByQuizId(String quizId);
}
