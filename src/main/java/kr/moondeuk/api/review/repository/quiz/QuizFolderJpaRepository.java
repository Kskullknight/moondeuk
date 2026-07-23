package kr.moondeuk.api.review.repository.quiz;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

interface QuizFolderJpaRepository extends JpaRepository<QuizFolderJpaEntity, String> {

    // quizId로 소유자·활성/삭제 상태를 조인해 읽기 모델로 투영한다.
    @Query("SELECT new kr.moondeuk.api.review.repository.quiz.QuizReviewAccess(" +
            "f.memberId, q.active, f.active, f.deleted) " +
            "FROM QuizFolderJpaEntity f JOIN f.quizzes q WHERE q.id = :quizId")
    Optional<QuizReviewAccess> findReviewAccessByQuizId(@Param("quizId") String quizId);

    // 목록 화면용 — 퀴즈 컬렉션을 fetch join으로 함께 로드해 N+1을 피한다
    @Query("""
            SELECT DISTINCT f FROM QuizFolderJpaEntity f
            LEFT JOIN FETCH f.quizzes
            WHERE f.memberId = :memberId AND f.deleted = false
            ORDER BY f.updatedAt DESC
            """)
    List<QuizFolderJpaEntity> findAllActiveByMemberId(@Param("memberId") String memberId);

    // 폴더별로 "마지막 채점이 EASY"인 퀴즈 수를 센다 (삭제된 폴더·퀴즈 제외).
    // review_log를 읽지만 폴더 기준 집계라 이 애그리거트에 배치 — JPQL은 엔티티 이름 기반이라 패키지 경계와 무관.
    @Query("""
            SELECT new kr.moondeuk.api.review.repository.quiz.FolderMasteredRow(f.id, COUNT(DISTINCT q.id))
            FROM QuizFolderJpaEntity f JOIN f.quizzes q, ReviewLogJpaEntity l
            WHERE l.quizId = q.id
              AND f.memberId = :memberId AND f.deleted = false AND q.deleted = false
              AND l.grade = kr.moondeuk.api.review.domain.Grade.EASY
              AND l.reviewedAt = (SELECT MAX(l2.reviewedAt) FROM ReviewLogJpaEntity l2
                                  WHERE l2.quizId = q.id)
            GROUP BY f.id
            """)
    List<FolderMasteredRow> countMasteredByMember(@Param("memberId") String memberId);
}
