package kr.moondeuk.api.review.quiz.repository;

import kr.moondeuk.api.review.quiz.domain.FolderProgress;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDateTime;
import java.util.List;

public interface QuizFolderJpaRepository extends JpaRepository<QuizFolderJpaEntity, String> {

    // 하드 삭제 purge 용 — soft-delete 여부와 무관하게 회원의 모든 폴더(+퀴즈)를 로드한다
    @Query("""
            SELECT DISTINCT f FROM QuizFolderJpaEntity f
            LEFT JOIN FETCH f.quizzes
            WHERE f.memberId = :memberId
            """)
    List<QuizFolderJpaEntity> findAllByMemberId(@Param("memberId") String memberId);


    // 목록 화면용 — 퀴즈 컬렉션을 fetch join으로 함께 로드해 N+1을 피한다. 리그 문제집(LEAGUE)은 숨긴다(리그 v3)
    @Query("""
            SELECT DISTINCT f FROM QuizFolderJpaEntity f
            LEFT JOIN FETCH f.quizzes
            WHERE f.memberId = :memberId AND f.deleted = false
              AND f.purpose = kr.moondeuk.api.review.quiz.domain.QuizFolderPurpose.NORMAL
            ORDER BY f.updatedAt DESC
            """)
    List<QuizFolderJpaEntity> findAllActiveByMemberId(@Param("memberId") String memberId);

    // 폴더별 진척도 분자(DEV-412): Σ min(max_stability / 7, 1) — "일주일 뒤 90% 기억 상태(S ≥ 7)에
    // 도달한 적 있는" 퀴즈의 부분 점수 합. review_card 를 읽지만 폴더 기준 집계라 이 애그리거트에
    // 배치 — JPQL은 엔티티 이름 기반이라 패키지 경계와 무관. 미복습(max_stability NULL)은 제외
    // (분자에 0을 더하는 것과 같고, 분모 quizCount 는 서비스가 그대로 쓴다).
    // 목표값 7은 FolderProgress.TARGET_STABILITY_DAYS 한 곳에서만 관리한다(컴파일 타임 상수 결합).
    @Query("SELECT new kr.moondeuk.api.review.quiz.repository.FolderProgressRow(f.id, "
            + "SUM(CASE WHEN rc.maxStability >= " + FolderProgress.TARGET_STABILITY_DAYS
            + " THEN 1.0 ELSE rc.maxStability / " + FolderProgress.TARGET_STABILITY_DAYS + " END)) "
            + "FROM QuizFolderJpaEntity f JOIN f.quizzes q, ReviewCardJpaEntity rc "
            + "WHERE rc.quizId = q.id AND rc.maxStability IS NOT NULL "
            + "AND f.memberId = :memberId AND f.deleted = false AND q.deleted = false "
            + "GROUP BY f.id")
    List<FolderProgressRow> sumProgressByMember(@Param("memberId") String memberId);

    // 단건 조회(DEV-401)용 — 위와 같은 기준을 폴더 하나로 한정해 집계한다. 카드가 없으면 0.
    @Query("SELECT COALESCE(SUM(CASE WHEN rc.maxStability >= " + FolderProgress.TARGET_STABILITY_DAYS
            + " THEN 1.0 ELSE rc.maxStability / " + FolderProgress.TARGET_STABILITY_DAYS + " END), 0.0) "
            + "FROM QuizFolderJpaEntity f JOIN f.quizzes q, ReviewCardJpaEntity rc "
            + "WHERE rc.quizId = q.id AND rc.maxStability IS NOT NULL "
            + "AND f.id = :folderId AND f.deleted = false AND q.deleted = false")
    double sumProgressInFolder(@Param("folderId") String folderId);

    // 재생성 상태(DEV-634) — regenerated_at·regeneration_job_id 는 엔티티에 매핑하지 않고 네이티브로만 다룬다.
    // [regenerated_at, 진행 중 잡 id] 한 행 (폴더가 없으면 빈 리스트).
    @Query(value = "SELECT f.regenerated_at, CASE WHEN EXISTS(SELECT 1 FROM quiz_generation_job j "
            + "WHERE j.job_id = f.regeneration_job_id AND j.status IN ('PENDING','RUNNING')) "
            + "THEN f.regeneration_job_id END FROM quiz_folder f WHERE f.folder_id = :folderId", nativeQuery = true)
    List<Object[]> findRegenerationState(@Param("folderId") String folderId);

    @Modifying
    // regenerated_at 가드 — 검증 뒤 앞선 재생성이 끝났으면(이 리포트 완료 이후 재생성) 선점하지 않는다.
    // 생성 중 폴더(DEV-694, generating_job_id)도 선점하지 않는다 — 문항이 아직 다 붙지 않았다.
    // 경계는 RegenerationAccessPolicy.alreadyRegenerated(regenerated_at ≥ completed_at)와 같다.
    @Query(value = "UPDATE quiz_folder SET regeneration_job_id = :jobId WHERE folder_id = :folderId "
            + "AND (regenerated_at IS NULL OR regenerated_at < :reportCompletedAt) "
            + "AND generating_job_id IS NULL "
            + "AND NOT EXISTS (SELECT 1 FROM quiz_generation_job j WHERE j.job_id = quiz_folder.regeneration_job_id "
            + "AND j.status IN ('PENDING','RUNNING'))", nativeQuery = true)
    int claimRegeneration(@Param("folderId") String folderId, @Param("jobId") String jobId,
                          @Param("reportCompletedAt") LocalDateTime reportCompletedAt);

    @Modifying
    @Query(value = "UPDATE quiz_folder SET regeneration_job_id = NULL "
            + "WHERE folder_id = :folderId AND regeneration_job_id = :jobId", nativeQuery = true)
    int releaseRegeneration(@Param("folderId") String folderId, @Param("jobId") String jobId);

    @Modifying
    @Query(value = "UPDATE quiz_folder SET regenerated_at = :now WHERE folder_id = :folderId", nativeQuery = true)
    int markRegenerated(@Param("folderId") String folderId, @Param("now") LocalDateTime now);

    // 생성 중 폴더(DEV-694) — 그 잡이 걸어 둔 표식일 때만 푼다
    @Modifying
    @Query(value = "UPDATE quiz_folder SET generating_job_id = NULL "
            + "WHERE folder_id = :folderId AND generating_job_id = :jobId", nativeQuery = true)
    int releaseGenerating(@Param("folderId") String folderId, @Param("jobId") String jobId);

    @Modifying
    @Query(value = "UPDATE quiz_folder SET name = :name, updated_at = :now WHERE folder_id = :folderId",
            nativeQuery = true)
    int rename(@Param("folderId") String folderId, @Param("name") String name, @Param("now") LocalDateTime now);

    @Modifying
    @Query(value = "DELETE FROM quiz_folder_source WHERE folder_id = :folderId AND file_id IN (:fileIds)",
            nativeQuery = true)
    int removeSources(@Param("folderId") String folderId, @Param("fileIds") List<String> fileIds);
}
