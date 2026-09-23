package kr.moondeuk.api.review.reviewcard.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

import kr.moondeuk.api.review.reviewcard.domain.ReviewCardState;

public interface ReviewCardJpaRepository extends JpaRepository<ReviewCardJpaEntity, String> {

    // 하드 삭제 purge 용
    void deleteAllByQuizIdIn(Collection<String> quizIds);

    // 채점 반영 조건부 갱신(DEV-536) — due 가 읽은 값 그대로일 때만 쓴다. 읽기-검사(DEV-253)는
    // 동시 요청을 못 거르므로, 갱신 자체를 낙관적 잠금으로 삼아 영향 행 수로 승패를 가른다.
    // max_stability 는 엔티티 updateFrom 의 단조 증가 규칙(DEV-412)을 CASE 로 그대로 옮겼다.
    @Modifying
    @Query("UPDATE ReviewCardJpaEntity c SET "
            + "c.stability = :stability, "
            + "c.difficulty = :difficulty, "
            + "c.maxStability = CASE "
            + "  WHEN c.maxStability IS NULL THEN :stability "
            + "  WHEN :stability IS NULL THEN c.maxStability "
            + "  WHEN c.maxStability < :stability THEN :stability "
            + "  ELSE c.maxStability END, "
            + "c.state = :state, "
            + "c.dueAt = :dueAt, "
            + "c.lastReviewedAt = :lastReviewedAt "
            + "WHERE c.quizId = :quizId AND c.dueAt = :expectedDueAt")
    int updateIfDueMatches(@Param("quizId") String quizId,
                           @Param("stability") Double stability,
                           @Param("difficulty") Double difficulty,
                           @Param("state") ReviewCardState state,
                           @Param("dueAt") Instant dueAt,
                           @Param("lastReviewedAt") Instant lastReviewedAt,
                           @Param("expectedDueAt") Instant expectedDueAt);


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

    // 반복 모드 연습 큐 1단계 — id 만 뽑아 서비스가 섞고 limit 절삭한 뒤 2단계로 보강한다(전체 보강 회피, 2026-09-23 최종 리뷰).
    @Query("SELECT c.quizId "
            + "FROM ReviewCardJpaEntity c, QuizFolderJpaEntity f JOIN f.quizzes q "
            + "WHERE c.quizId = q.id "
            + "AND f.memberId = :memberId "
            + "AND q.active = true AND q.deleted = false "
            + "AND f.active = true AND f.deleted = false")
    List<String> findActiveQuizIds(@Param("memberId") String memberId);

    // 반복 모드 연습 큐 2단계 — 1단계가 섞고 절삭한 id 들만 findDueBefore 와 동일한 조인·필터로 보강한다.
    // f.memberId 조건은 id 가 이미 같은 회원 것이더라도 방어적으로 유지한다(2026-09-23 최종 리뷰).
    @Query("SELECT new kr.moondeuk.api.review.reviewcard.repository.TodayReviewRow("
            + "c.quizId, q.question, ch, c.dueAt, q.sourceName, q.sourceType, f.example) "
            + "FROM ReviewCardJpaEntity c, QuizFolderJpaEntity f JOIN f.quizzes q JOIN q.choices ch "
            + "WHERE c.quizId = q.id "
            + "AND INDEX(ch) = q.answerNumber "
            + "AND f.memberId = :memberId "
            + "AND c.quizId IN :quizIds "
            + "AND q.active = true AND q.deleted = false "
            + "AND f.active = true AND f.deleted = false")
    List<TodayReviewRow> findActiveByQuizIds(@Param("memberId") String memberId,
                                             @Param("quizIds") Collection<String> quizIds);

    // 홈 요약(DEV-421)의 오늘 전체 카운트용 — findDueBefore와 같은 활성·소유 필터로 id만 투영한다.
    @Query("SELECT c.quizId "
            + "FROM ReviewCardJpaEntity c, QuizFolderJpaEntity f JOIN f.quizzes q "
            + "WHERE c.quizId = q.id "
            + "AND f.memberId = :memberId "
            + "AND q.active = true AND q.deleted = false "
            + "AND f.active = true AND f.deleted = false "
            + "AND c.dueAt < :end")
    List<String> findDueQuizIds(@Param("memberId") String memberId,
                                @Param("end") Instant end);

    // 큐 카드들의 객관식 보기 배치 조회(DEV-412) — 카드당 조회(N+1)를 피하고 한 번에 읽는다.
    // choice_order(@OrderColumn) 오름차순으로 정렬해 저장 순서를 보존한다.
    @Query("SELECT new kr.moondeuk.api.review.reviewcard.repository.QuizChoiceRow("
            + "q.id, INDEX(ch), ch) "
            + "FROM QuizFolderJpaEntity f JOIN f.quizzes q JOIN q.choices ch "
            + "WHERE q.id IN :quizIds "
            + "ORDER BY q.id ASC, INDEX(ch) ASC")
    List<QuizChoiceRow> findChoicesByQuizIds(@Param("quizIds") Collection<String> quizIds);

    // 큐 카드들의 누적 정답 횟수(DEV-412·DEV-482) — 퀴즈별 상관 서브쿼리 대신 한 번의 group-by 집계.
    // GOOD 만 센다: 앱은 객관식 정답을 GOOD, 오답을 AGAIN 으로 보내며 오답은 회상형 전환을 일으키지 않는다.
    @Query("SELECT new kr.moondeuk.api.review.reviewcard.repository.QuizGradedCountRow("
            + "l.quizId, COUNT(l)) "
            + "FROM ReviewLogJpaEntity l WHERE l.quizId IN :quizIds "
            + "AND l.grade = kr.moondeuk.api.review.reviewlog.domain.Grade.GOOD "
            + "GROUP BY l.quizId")
    List<QuizGradedCountRow> countGradedByQuizIds(@Param("quizIds") Collection<String> quizIds);

    // 푸시 발사 예약(DEV-528): 가장 이른 미래 due — 활성·소유 필터는 findDueBefore 와 동일.
    @Query("SELECT MIN(c.dueAt) "
            + "FROM ReviewCardJpaEntity c, QuizFolderJpaEntity f JOIN f.quizzes q "
            + "WHERE c.quizId = q.id "
            + "AND f.memberId = :memberId "
            + "AND q.active = true AND q.deleted = false "
            + "AND f.active = true AND f.deleted = false "
            + "AND c.dueAt > :now")
    Instant findNextDueAfter(@Param("memberId") String memberId, @Param("now") Instant now);

    // 푸시 발사 직전 재검증(DEV-528): 지금 풀 카드가 실제로 있는지 — 없으면 빈 푸시를 쏘지 않는다.
    @Query("SELECT MIN(c.dueAt) "
            + "FROM ReviewCardJpaEntity c, QuizFolderJpaEntity f JOIN f.quizzes q "
            + "WHERE c.quizId = q.id "
            + "AND f.memberId = :memberId "
            + "AND q.active = true AND q.deleted = false "
            + "AND f.active = true AND f.deleted = false "
            + "AND c.dueAt <= :now")
    Instant findEarliestDueBefore(@Param("memberId") String memberId, @Param("now") Instant now);
}
