package kr.moondeuk.api.review.quiz.repository;

import kr.moondeuk.api.review.quiz.domain.FolderProgress;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;

public interface QuizFolderJpaRepository extends JpaRepository<QuizFolderJpaEntity, String> {

    // 하드 삭제 purge 용 — soft-delete 여부와 무관하게 회원의 모든 폴더(+퀴즈)를 로드한다
    @Query("""
            SELECT DISTINCT f FROM QuizFolderJpaEntity f
            LEFT JOIN FETCH f.quizzes
            WHERE f.memberId = :memberId
            """)
    List<QuizFolderJpaEntity> findAllByMemberId(@Param("memberId") String memberId);


    // 목록 화면용 — 퀴즈 컬렉션을 fetch join으로 함께 로드해 N+1을 피한다
    @Query("""
            SELECT DISTINCT f FROM QuizFolderJpaEntity f
            LEFT JOIN FETCH f.quizzes
            WHERE f.memberId = :memberId AND f.deleted = false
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
}
