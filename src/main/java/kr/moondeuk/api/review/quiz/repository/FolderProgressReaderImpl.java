package kr.moondeuk.api.review.quiz.repository;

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

    @Override
    public long masteredCount(String folderId) {
        return jpa.countMasteredInFolder(folderId);
    }
}
