package kr.moondeuk.api.review.reviewlog.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.Collection;
import java.util.List;

public interface ReviewLogJpaRepository extends JpaRepository<ReviewLogJpaEntity, String> {

    // 하드 삭제 purge 용
    void deleteAllByQuizIdIn(Collection<String> quizIds);

    // 홈 요약(DEV-421)의 오늘 완료 카운트용 — 회원 소유로만 거른다.
    // 이미 한 채점의 기록이므로 퀴즈·폴더의 삭제/비활성과 무관하게 포함한다.
    @Query("SELECT DISTINCT l.quizId "
            + "FROM ReviewLogJpaEntity l, QuizFolderJpaEntity f JOIN f.quizzes q "
            + "WHERE l.quizId = q.id AND f.memberId = :memberId "
            + "AND l.reviewedAt >= :since")
    List<String> findReviewedQuizIds(@Param("memberId") String memberId,
                                     @Param("since") Instant since);

    // 홈 요약(DEV-421)의 주간 수행·스트릭용 채점 시각 — 위와 같은 회원 스코프.
    @Query("SELECT l.reviewedAt "
            + "FROM ReviewLogJpaEntity l, QuizFolderJpaEntity f JOIN f.quizzes q "
            + "WHERE l.quizId = q.id AND f.memberId = :memberId "
            + "AND l.reviewedAt >= :since")
    List<Instant> findReviewedAt(@Param("memberId") String memberId,
                                 @Param("since") Instant since);

    // 리그 잠금 해제(DEV-668 D9)의 "내 문제 당일 풀이 수" — [from, to) 창, 회원 소유 퀴즈. 위와 같은 스코프.
}
