package kr.moondeuk.api.review.reviewcard.repository;

import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.util.Optional;

@Repository
public class MemberDueReaderImpl implements MemberDueReader {

    private final ReviewCardJpaRepository jpa;

    public MemberDueReaderImpl(ReviewCardJpaRepository jpa) {
        this.jpa = jpa;
    }

    @Override
    public Optional<Instant> nextDueAfter(String memberId, Instant now) {
        return Optional.ofNullable(jpa.findNextDueAfter(memberId, now));
    }

    @Override
    public boolean hasDueAt(String memberId, Instant now) {
        return jpa.findEarliestDueBefore(memberId, now) != null;
    }
}
