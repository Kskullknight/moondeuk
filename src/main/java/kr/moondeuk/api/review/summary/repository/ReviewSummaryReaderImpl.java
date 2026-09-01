package kr.moondeuk.api.review.summary.repository;

import kr.moondeuk.api.review.reviewcard.repository.ReviewCardJpaRepository;
import kr.moondeuk.api.review.reviewlog.repository.ReviewLogJpaRepository;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.util.List;

// 카드(due)와 채점 로그를 각 애그리거트의 JPA 리포지토리에서 읽어 요약용으로 묶는다.
@Repository
public class ReviewSummaryReaderImpl implements ReviewSummaryReader {

    private final ReviewCardJpaRepository reviewCardJpaRepository;
    private final ReviewLogJpaRepository reviewLogJpaRepository;

    public ReviewSummaryReaderImpl(ReviewCardJpaRepository reviewCardJpaRepository,
                                   ReviewLogJpaRepository reviewLogJpaRepository) {
        this.reviewCardJpaRepository = reviewCardJpaRepository;
        this.reviewLogJpaRepository = reviewLogJpaRepository;
    }

    @Override
    public List<String> dueQuizIds(String memberId, Instant endExclusive) {
        return reviewCardJpaRepository.findDueQuizIds(memberId, endExclusive);
    }

    @Override
    public List<String> reviewedQuizIds(String memberId, Instant sinceInclusive) {
        return reviewLogJpaRepository.findReviewedQuizIds(memberId, sinceInclusive);
    }

    @Override
    public List<Instant> reviewedAt(String memberId, Instant sinceInclusive) {
        return reviewLogJpaRepository.findReviewedAt(memberId, sinceInclusive);
    }
}
