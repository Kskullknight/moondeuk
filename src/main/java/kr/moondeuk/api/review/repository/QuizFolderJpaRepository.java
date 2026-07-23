package kr.moondeuk.api.review.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

interface QuizFolderJpaRepository extends JpaRepository<QuizFolderJpaEntity, String> {

    // quizId로 소유자·활성/삭제 상태를 조인해 읽기 모델로 투영한다.
    @Query("SELECT new kr.moondeuk.api.review.repository.QuizReviewAccess(" +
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
}
