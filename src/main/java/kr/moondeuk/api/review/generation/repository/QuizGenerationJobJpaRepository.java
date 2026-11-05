package kr.moondeuk.api.review.generation.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.List;

public interface QuizGenerationJobJpaRepository extends JpaRepository<QuizGenerationJobJpaEntity, String> {

    // 하드 삭제 purge 용
    List<QuizGenerationJobJpaEntity> findAllByMemberId(String memberId);

    // 일일 공정사용 가드(2026-10 개편) — 기준 시각 이후 생성 시작한 파일 수. 잡 상태와 무관하게 센다
    // (실패·환불돼도 시도는 시도 — 재시도 루프 남용을 막는 게 목적이라 성공 여부로 깎아주지 않는다).
    @Query("""
            SELECT COUNT(f) FROM QuizGenerationJobJpaEntity j JOIN j.files f
            WHERE j.memberId = :memberId AND j.createdAt >= :since
            """)
    int countFilesStartedSince(@Param("memberId") String memberId, @Param("since") Instant since);

    // 재기동 크레딧 정산용 — PENDING/RUNNING 잡 전체 로드 (bulk-fail 전 호출). 큐 경로 잡(DEV-694)은 제외 —
    // 상태가 DB·큐에 남아 재기동 뒤 재전달·정체 감시가 이어서 처리한다
    @Query("""
            SELECT j FROM QuizGenerationJobJpaEntity j
            WHERE j.status IN (kr.moondeuk.api.review.generation.domain.QuizGenerationStatus.PENDING,
                               kr.moondeuk.api.review.generation.domain.QuizGenerationStatus.RUNNING)
              AND j.pipeline = kr.moondeuk.api.review.generation.domain.QuizGenerationJob.Pipeline.ASYNC
            """)
    List<QuizGenerationJobJpaEntity> findAllUnfinished();

    // 진행 중 동일 생성 요청 중복 방지(2.0 호환) — 그 회원의 PENDING/RUNNING 잡 (파일 목록은 EAGER 로 함께 로드)
    @Query("""
            SELECT j FROM QuizGenerationJobJpaEntity j
            WHERE j.memberId = :memberId
              AND j.status IN (kr.moondeuk.api.review.generation.domain.QuizGenerationStatus.PENDING,
                               kr.moondeuk.api.review.generation.domain.QuizGenerationStatus.RUNNING)
            """)
    List<QuizGenerationJobJpaEntity> findAllUnfinishedByMemberId(@Param("memberId") String memberId);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("""
            UPDATE QuizGenerationJobJpaEntity j
            SET j.status = kr.moondeuk.api.review.generation.domain.QuizGenerationStatus.FAILED,
                j.errorMessage = '서버가 재시작되어 작업이 중단되었습니다.'
            WHERE j.status IN (kr.moondeuk.api.review.generation.domain.QuizGenerationStatus.PENDING,
                               kr.moondeuk.api.review.generation.domain.QuizGenerationStatus.RUNNING)
              AND j.pipeline = kr.moondeuk.api.review.generation.domain.QuizGenerationJob.Pipeline.ASYNC
            """)
    int markAllUnfinishedAsFailed();

    // 진행률 전용(DEV-655) — 높을 때만 올리고 파일 행은 건드리지 않는다
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("""
            UPDATE QuizGenerationJobJpaEntity j
            SET j.progress = :progress, j.updatedAt = :now
            WHERE j.id = :jobId AND j.progress < :progress
            """)
    int raiseProgress(@Param("jobId") String jobId, @Param("progress") int progress, @Param("now") Instant now);
}
