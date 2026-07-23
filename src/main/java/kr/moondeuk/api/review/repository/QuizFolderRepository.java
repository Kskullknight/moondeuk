package kr.moondeuk.api.review.repository;

import kr.moondeuk.api.review.domain.QuizFolder;

import java.util.Optional;

public interface QuizFolderRepository {

    QuizFolder save(QuizFolder folder);

    Optional<QuizFolder> findById(String folderId);

    // 폴더와 포함된 퀴즈 전체를 soft-delete 한다 (FR-QUIZ-13, NFR-08)
    void delete(QuizFolder folder);
}
