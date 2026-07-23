package kr.moondeuk.api.review.reviewcard.repository;

import org.springframework.stereotype.Repository;

import java.util.Optional;

@Repository
public class QuizReviewAccessReaderImpl implements QuizReviewAccessReader {

    private final ReviewCardJpaRepository jpa;

    public QuizReviewAccessReaderImpl(ReviewCardJpaRepository jpa) {
        this.jpa = jpa;
    }

    @Override
    public Optional<QuizReviewAccess> findByQuizId(String quizId) {
        return jpa.findReviewAccessByQuizId(quizId);
    }
}
