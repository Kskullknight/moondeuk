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
    public List<FolderProgressRow> progressSumsByMember(String memberId) {
        return jpa.sumProgressByMember(memberId);
    }

    @Override
    public double progressSum(String folderId) {
        return jpa.sumProgressInFolder(folderId);
    }
}
