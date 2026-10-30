package kr.moondeuk.api.review.reviewlog.repository;

import kr.moondeuk.api.review.reviewlog.domain.ReviewLog;
import org.springframework.stereotype.Repository;

@Repository
public class ReviewLogRepositoryImpl implements ReviewLogRepository {

    private final ReviewLogJpaRepository jpa;

    public ReviewLogRepositoryImpl(ReviewLogJpaRepository jpa) {
        this.jpa = jpa;
    }

    @Override
    public ReviewLog save(ReviewLog log) {
        // 복습 로그는 append-only 이력이므로 항상 삽입한다.
        jpa.save(toEntity(log));
        return log;
    }

    private static ReviewLogJpaEntity toEntity(ReviewLog l) {
        return new ReviewLogJpaEntity(l.getId(), l.getQuizId(), l.getGrade(),
                l.getOverdueDays(), l.getReviewedAt(), l.getSelectedChoice(), l.getSource());
    }
}
