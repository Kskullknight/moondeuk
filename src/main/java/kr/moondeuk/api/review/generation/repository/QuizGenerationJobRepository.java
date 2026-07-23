package kr.moondeuk.api.review.generation.repository;

import kr.moondeuk.api.review.generation.domain.QuizGenerationJob;

import java.util.Optional;

public interface QuizGenerationJobRepository {

    QuizGenerationJob save(QuizGenerationJob job);

    Optional<QuizGenerationJob> findById(String jobId);

    // 서버 재기동 시 PENDING/RUNNING 잔류분 정리
    int markAllUnfinishedAsFailed();
}
