package kr.moondeuk.api.review.reviewcard.repository;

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
    public List<TodayReviewRow> findDueBefore(String memberId, Instant endExclusive) {
        return jpa.findDueBefore(memberId, endExclusive);
    }

    @Override
    public List<TodayReviewRow> findDueInFolders(String memberId, List<String> folderIds, Instant nowInclusive) {
        return jpa.findDueInFolders(memberId, folderIds, nowInclusive);
    }
}
