package kr.moondeuk.api.review.generation.repository;

import kr.moondeuk.api.review.generation.domain.QuizGenerationJob;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.util.Optional;

@Repository
public class QuizGenerationJobRepositoryImpl implements QuizGenerationJobRepository {

    private final QuizGenerationJobJpaRepository jpa;

    public QuizGenerationJobRepositoryImpl(QuizGenerationJobJpaRepository jpa) {
        this.jpa = jpa;
    }

    @Override
    public QuizGenerationJob save(QuizGenerationJob job) {
        Optional<QuizGenerationJobJpaEntity> existing = jpa.findById(job.getId());
        if (existing.isPresent()) {
            QuizGenerationJobJpaEntity jobEntity = existing.get();
            jobEntity.updateFrom(job.getStatus(), job.getProgress(), job.getFolderId(), job.getErrorMessage());
            jpa.save(jobEntity);
        } else {
            jpa.save(QuizGenerationJobJpaEntity.from(job));
        }
        return job;
    }

    @Override
    public Optional<QuizGenerationJob> findById(String jobId) {
        return jpa.findById(jobId).map(QuizGenerationJobJpaEntity::toQuizGenerationJob);
    }

    @Override
    @Transactional
    public int markAllUnfinishedAsFailed() {
        return jpa.markAllUnfinishedAsFailed();
    }
}
