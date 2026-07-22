package kr.moondeuk.api.review.repository;

import kr.moondeuk.api.review.domain.QuizFolder;

import java.util.Optional;

public interface QuizFolderRepository {

    QuizFolder save(QuizFolder folder);

    Optional<QuizFolder> findById(String folderId);
}
