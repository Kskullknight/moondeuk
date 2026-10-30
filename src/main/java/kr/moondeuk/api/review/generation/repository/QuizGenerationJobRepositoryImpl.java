package kr.moondeuk.api.review.generation.repository;

import kr.moondeuk.api.review.generation.domain.QuizGenerationJob;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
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
            jobEntity.updateFrom(job);
            jpa.save(jobEntity);
        } else {
            jpa.save(QuizGenerationJobJpaEntity.from(job));
        }
        return job;
    }

    @Override
    public void deleteById(String jobId) {
        jpa.deleteById(jobId);
    }

    @Override
    public Optional<QuizGenerationJob> findById(String jobId) {
        return jpa.findById(jobId).map(QuizGenerationJobJpaEntity::toQuizGenerationJob);
    }

    @Override
    public int countFilesStartedSince(String memberId, Instant since) {
        return jpa.countFilesStartedSince(memberId, since);
    }

    @Override
    public List<QuizGenerationJob> findAllUnfinishedByMemberId(String memberId) {
        return jpa.findAllUnfinishedByMemberId(memberId).stream()
                .map(QuizGenerationJobJpaEntity::toQuizGenerationJob)
                .toList();
    }

    @Override
    public List<QuizGenerationJob> findAllUnfinished() {
        return jpa.findAllUnfinished().stream()
                .map(QuizGenerationJobJpaEntity::toQuizGenerationJob)
                .toList();
    }

    @Override
    @Transactional
    public int markAllUnfinishedAsFailed() {
        return jpa.markAllUnfinishedAsFailed();
    }
}
