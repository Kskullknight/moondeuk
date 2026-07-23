package kr.moondeuk.api.review.repository.quiz;

import org.springframework.stereotype.Repository;

import java.util.Optional;

@Repository
public class QuizReviewAccessReaderImpl implements QuizReviewAccessReader {

    private final QuizFolderJpaRepository jpa;

    public QuizReviewAccessReaderImpl(QuizFolderJpaRepository jpa) {
        this.jpa = jpa;
    }

    @Override
    public Optional<QuizReviewAccess> findByQuizId(String quizId) {
        return jpa.findReviewAccessByQuizId(quizId);
    }
}
