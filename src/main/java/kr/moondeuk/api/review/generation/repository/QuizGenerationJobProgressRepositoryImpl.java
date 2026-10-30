package kr.moondeuk.api.review.generation.repository;

import java.time.Instant;

import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
public class QuizGenerationJobProgressRepositoryImpl implements QuizGenerationJobProgressRepository {

    private final QuizGenerationJobJpaRepository jpa;

    public QuizGenerationJobProgressRepositoryImpl(QuizGenerationJobJpaRepository jpa) {
        this.jpa = jpa;
    }

    @Override
    @Transactional
    public void raiseProgress(String jobId, int progress) {
        jpa.raiseProgress(jobId, progress, Instant.now());
    }
}
