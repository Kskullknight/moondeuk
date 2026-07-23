package kr.moondeuk.api.review.repository.quiz;

import org.springframework.stereotype.Repository;

import java.util.List;

@Repository
public class FolderProgressReaderImpl implements FolderProgressReader {

    private final QuizFolderJpaRepository jpa;

    public FolderProgressReaderImpl(QuizFolderJpaRepository jpa) {
        this.jpa = jpa;
    }

    @Override
    public List<FolderMasteredRow> masteredCountsByMember(String memberId) {
        return jpa.countMasteredByMember(memberId);
    }
}
