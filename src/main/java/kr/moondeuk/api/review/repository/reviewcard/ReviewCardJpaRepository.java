package kr.moondeuk.api.review.repository.reviewcard;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.List;

interface ReviewCardJpaRepository extends JpaRepository<ReviewCardJpaEntity, String> {

    // 카드(due)와 퀴즈(내용)를 quiz_id로 조인하고, 소유자·활성/삭제·due 창으로 걸러 due 오름차순 투영한다.
    @Query("SELECT new kr.moondeuk.api.review.repository.reviewcard.TodayReviewRow(c.quizId, q.question, q.answer, c.dueAt) "
            + "FROM ReviewCardJpaEntity c, QuizFolderJpaEntity f JOIN f.quizzes q "
            + "WHERE c.quizId = q.id "
            + "AND f.memberId = :memberId "
            + "AND q.active = true AND q.deleted = false "
            + "AND f.active = true AND f.deleted = false "
            + "AND c.dueAt >= :start AND c.dueAt < :end "
            + "ORDER BY c.dueAt ASC")
    List<TodayReviewRow> findDueBetween(@Param("memberId") String memberId,
                                        @Param("start") Instant start,
                                        @Param("end") Instant end);
}
