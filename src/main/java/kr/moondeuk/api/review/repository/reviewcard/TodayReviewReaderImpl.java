package kr.moondeuk.api.review.repository.reviewcard;

import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.util.List;

@Repository
public class TodayReviewReaderImpl implements TodayReviewReader {

    private final ReviewCardJpaRepository jpa;

    public TodayReviewReaderImpl(ReviewCardJpaRepository jpa) {
        this.jpa = jpa;
    }

    @Override
    public List<TodayReviewRow> findDueBetween(String memberId, Instant startInclusive, Instant endExclusive) {
        return jpa.findDueBetween(memberId, startInclusive, endExclusive);
    }
}
