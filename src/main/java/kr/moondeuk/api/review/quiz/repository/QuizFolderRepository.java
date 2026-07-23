package kr.moondeuk.api.review.quiz.repository;

import kr.moondeuk.api.review.quiz.domain.QuizFolder;

import java.util.List;
import java.util.Optional;

public interface QuizFolderRepository {

    QuizFolder save(QuizFolder folder);

    Optional<QuizFolder> findById(String folderId);

    // 회원의 폴더 목록 — 삭제된 폴더 제외, 최근 수정순
    List<QuizFolder> findAllByMemberId(String memberId);

    // 폴더와 포함된 퀴즈 전체를 soft-delete 한다 (FR-QUIZ-13, NFR-08)
    void delete(QuizFolder folder);
}
