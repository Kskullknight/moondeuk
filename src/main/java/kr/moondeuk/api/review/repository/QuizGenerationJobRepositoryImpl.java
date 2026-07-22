package kr.moondeuk.api.review.repository;

import kr.moondeuk.api.review.domain.QuizGenerationJob;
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
            QuizGenerationJobJpaEntity managed = existing.get();
            managed.updateFrom(job.getStatus(), job.getProgress(), job.getFolderId(), job.getErrorMessage());
            jpa.save(managed);
        } else {
            jpa.save(toEntity(job));
        }
        return job;
    }

    @Override
    public Optional<QuizGenerationJob> findById(String jobId) {
        return jpa.findById(jobId).map(QuizGenerationJobRepositoryImpl::toDomain);
    }

    @Override
    @Transactional
    public int markAllUnfinishedAsFailed() {
        return jpa.markAllUnfinishedAsFailed();
    }

    private static QuizGenerationJobJpaEntity toEntity(QuizGenerationJob job) {
        return new QuizGenerationJobJpaEntity(job.getId(), job.getMemberId(), job.getConnectionId(),
                job.getSourceReference(), job.getStatus(), job.getProgress(), job.getFolderId(),
                job.getErrorMessage(), job.getCreatedAt());
    }

    private static QuizGenerationJob toDomain(QuizGenerationJobJpaEntity entity) {
        return QuizGenerationJob.reconstitute(entity.id, entity.memberId, entity.connectionId,
                entity.sourceReference, entity.status, entity.progress, entity.folderId,
                entity.errorMessage, entity.createdAt);
    }
}
