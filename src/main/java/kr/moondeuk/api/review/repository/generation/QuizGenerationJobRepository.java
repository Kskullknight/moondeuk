package kr.moondeuk.api.review.repository.generation;

import kr.moondeuk.api.review.domain.QuizGenerationJob;

import java.util.Optional;

public interface QuizGenerationJobRepository {

    QuizGenerationJob save(QuizGenerationJob job);

    Optional<QuizGenerationJob> findById(String jobId);

    // 서버 재기동 시 PENDING/RUNNING 잔류분 정리
    int markAllUnfinishedAsFailed();
}
