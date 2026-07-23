package kr.moondeuk.api.review.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;

interface ReviewLogJpaRepository extends JpaRepository<ReviewLogJpaEntity, String> {

    // 폴더별로 "마지막 채점이 EASY"인 퀴즈 수를 센다 (삭제된 폴더·퀴즈 제외)
    @Query("""
            SELECT new kr.moondeuk.api.review.repository.FolderMasteredRow(f.id, COUNT(DISTINCT q.id))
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
