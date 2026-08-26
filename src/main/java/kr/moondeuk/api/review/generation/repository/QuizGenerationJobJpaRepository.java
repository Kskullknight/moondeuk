package kr.moondeuk.api.review.generation.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

import java.util.List;

public interface QuizGenerationJobJpaRepository extends JpaRepository<QuizGenerationJobJpaEntity, String> {

    // 하드 삭제 purge 용
    List<QuizGenerationJobJpaEntity> findAllByMemberId(String memberId);

    // 재기동 크레딧 정산용 — PENDING/RUNNING 잡 전체 로드 (bulk-fail 전 호출)
    @Query("""
            SELECT j FROM QuizGenerationJobJpaEntity j
            WHERE j.status IN (kr.moondeuk.api.review.generation.domain.QuizGenerationStatus.PENDING,
                               kr.moondeuk.api.review.generation.domain.QuizGenerationStatus.RUNNING)
            """)
    List<QuizGenerationJobJpaEntity> findAllUnfinished();

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("""
            UPDATE QuizGenerationJobJpaEntity j
            SET j.status = kr.moondeuk.api.review.generation.domain.QuizGenerationStatus.FAILED,
                j.errorMessage = '서버가 재시작되어 작업이 중단되었습니다.'
            WHERE j.status IN (kr.moondeuk.api.review.generation.domain.QuizGenerationStatus.PENDING,
                               kr.moondeuk.api.review.generation.domain.QuizGenerationStatus.RUNNING)
            """)
    int markAllUnfinishedAsFailed();
}
