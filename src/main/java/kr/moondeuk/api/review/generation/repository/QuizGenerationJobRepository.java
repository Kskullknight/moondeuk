package kr.moondeuk.api.review.generation.repository;

import kr.moondeuk.api.review.generation.domain.QuizGenerationJob;

import java.util.List;
import java.util.Optional;

public interface QuizGenerationJobRepository {

    QuizGenerationJob save(QuizGenerationJob job);

    Optional<QuizGenerationJob> findById(String jobId);

    // 서버 재기동 시 PENDING/RUNNING 잔류분 조회 — 크레딧 정산 후 bulk-fail 전 사용
    List<QuizGenerationJob> findAllUnfinished();

    // 서버 재기동 시 PENDING/RUNNING 잔류분 정리
    int markAllUnfinishedAsFailed();
}
