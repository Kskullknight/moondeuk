package kr.moondeuk.api.review.repository;

import org.springframework.stereotype.Repository;

import java.util.List;

@Repository
public class FolderProgressReaderImpl implements FolderProgressReader {

    private final ReviewLogJpaRepository jpa;

    public FolderProgressReaderImpl(ReviewLogJpaRepository jpa) {
        this.jpa = jpa;
    }

    @Override
    public List<FolderMasteredRow> masteredCountsByMember(String memberId) {
        return jpa.countMasteredByMember(memberId);
    }
}
