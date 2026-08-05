package kr.moondeuk.api.review.quiz.repository;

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

    // 폴더별로 "마지막 채점이 EASY"인 퀴즈 수를 센다 (삭제된 폴더·퀴즈 제외).
    // review_log를 읽지만 폴더 기준 집계라 이 애그리거트에 배치 — JPQL은 엔티티 이름 기반이라 패키지 경계와 무관.
    @Query("""
            SELECT new kr.moondeuk.api.review.quiz.repository.FolderMasteredRow(f.id, COUNT(DISTINCT q.id))
            FROM QuizFolderJpaEntity f JOIN f.quizzes q, ReviewLogJpaEntity l
            WHERE l.quizId = q.id
              AND f.memberId = :memberId AND f.deleted = false AND q.deleted = false
              AND l.grade = kr.moondeuk.api.review.reviewlog.domain.Grade.EASY
              AND l.reviewedAt = (SELECT MAX(l2.reviewedAt) FROM ReviewLogJpaEntity l2
                                  WHERE l2.quizId = q.id)
            GROUP BY f.id
            """)
    List<FolderMasteredRow> countMasteredByMember(@Param("memberId") String memberId);

    // 단건 조회(DEV-401)용 — 위와 같은 기준을 폴더 하나로 한정해 집계한다.
    @Query("""
            SELECT COUNT(DISTINCT q.id)
            FROM QuizFolderJpaEntity f JOIN f.quizzes q, ReviewLogJpaEntity l
            WHERE l.quizId = q.id
              AND f.id = :folderId AND f.deleted = false AND q.deleted = false
              AND l.grade = kr.moondeuk.api.review.reviewlog.domain.Grade.EASY
              AND l.reviewedAt = (SELECT MAX(l2.reviewedAt) FROM ReviewLogJpaEntity l2
                                  WHERE l2.quizId = q.id)
            """)
    long countMasteredInFolder(@Param("folderId") String folderId);
}
