package kr.moondeuk.api.review.reviewcard.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface ReviewCardJpaRepository extends JpaRepository<ReviewCardJpaEntity, String> {

    // 하드 삭제 purge 용
    void deleteAllByQuizIdIn(Collection<String> quizIds);


    // 채점 대상 퀴즈의 소유자·활성/삭제 상태를 조인해 읽기 모델로 투영한다.
    // quiz 애그리거트 엔티티를 JPQL 이름으로 참조 — TodayReview 쿼리와 동일한 방식.
    @Query("SELECT new kr.moondeuk.api.review.reviewcard.repository.QuizReviewAccess(" +
            "f.memberId, q.active, f.active, f.deleted) " +
            "FROM QuizFolderJpaEntity f JOIN f.quizzes q WHERE q.id = :quizId")
    Optional<QuizReviewAccess> findReviewAccessByQuizId(@Param("quizId") String quizId);

    // 카드(due)와 퀴즈(내용)를 quiz_id로 조인하고, 소유자·활성/삭제·due 상한으로 걸러 due 오름차순 투영한다.
    // 연체(과거 due) 포함 — 하한을 두면 연체 카드가 잠금화면에서 영영 빠진다(DEV-254).
    // 정답 텍스트는 보기 번호(q.answerNumber)에 해당하는 보기(INDEX(ch) = answerNumber)를 조인해 투영한다.
    @Query("SELECT new kr.moondeuk.api.review.reviewcard.repository.TodayReviewRow("
            + "c.quizId, q.question, ch, c.dueAt, q.sourceName, q.sourceType, f.example) "
            + "FROM ReviewCardJpaEntity c, QuizFolderJpaEntity f JOIN f.quizzes q JOIN q.choices ch "
            + "WHERE c.quizId = q.id "
            + "AND INDEX(ch) = q.answerNumber "
            + "AND f.memberId = :memberId "
            + "AND q.active = true AND q.deleted = false "
            + "AND f.active = true AND f.deleted = false "
            + "AND c.dueAt < :end "
            + "ORDER BY c.dueAt ASC")
    List<TodayReviewRow> findDueBefore(@Param("memberId") String memberId,
                                       @Param("end") Instant end);

    // 폴더 복습: 지정 폴더들에서 due가 지난 카드만 due 오름차순 투영. 소유자·활성/삭제 필터는 동일.
    @Query("SELECT new kr.moondeuk.api.review.reviewcard.repository.TodayReviewRow("
            + "c.quizId, q.question, ch, c.dueAt, q.sourceName, q.sourceType, f.example) "
            + "FROM ReviewCardJpaEntity c, QuizFolderJpaEntity f JOIN f.quizzes q JOIN q.choices ch "
            + "WHERE c.quizId = q.id "
            + "AND INDEX(ch) = q.answerNumber "
            + "AND f.memberId = :memberId "
            + "AND f.id IN :folderIds "
            + "AND q.active = true AND q.deleted = false "
            + "AND f.active = true AND f.deleted = false "
            + "AND c.dueAt <= :now "
            + "ORDER BY c.dueAt ASC")
    List<TodayReviewRow> findDueInFolders(@Param("memberId") String memberId,
                                          @Param("folderIds") List<String> folderIds,
                                          @Param("now") Instant now);
}
