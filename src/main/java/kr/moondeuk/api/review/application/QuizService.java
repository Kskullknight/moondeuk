package kr.moondeuk.api.review.application;

import kr.moondeuk.api.review.domain.Quiz;
import kr.moondeuk.api.review.domain.QuizFolder;
import kr.moondeuk.api.review.exception.QuizFolderAccessDeniedException;
import kr.moondeuk.api.review.exception.QuizFolderNotFoundException;
import kr.moondeuk.api.review.exception.QuizNotFoundException;
import kr.moondeuk.api.review.repository.QuizFolderRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
public class QuizService {

    private final QuizFolderRepository folderRepository;

    public QuizFolder getQuizzes(String memberId, String folderId) {
        return loadOwnedFolder(memberId, folderId);
    }

    public Quiz editQuiz(String memberId, String folderId, String quizId,
                         String question, String answer) {
        if (question == null && answer == null) {
            throw new IllegalArgumentException("question과 answer 중 최소 하나는 포함해야 합니다.");
        }
        QuizFolder folder = loadOwnedFolder(memberId, folderId);
        if (question != null) {
            folder.editQuizQuestion(quizId, question);
        }
        if (answer != null) {
            folder.editQuizAnswer(quizId, answer);
        }
        folderRepository.save(folder);
        return folder.getQuiz(quizId)
                .orElseThrow(() -> new QuizNotFoundException(quizId));
    }

    public void deleteQuiz(String memberId, String folderId, String quizId) {
        QuizFolder folder = loadOwnedFolder(memberId, folderId);
        folder.removeQuiz(quizId);
        folderRepository.save(folder);
        // TODO(DEV-191): FSRS 복습 카드 도메인 도입 후 연관 카드 정리 연계 (인수 조건 2)
    }

    private QuizFolder loadOwnedFolder(String memberId, String folderId) {
        QuizFolder folder = folderRepository.findById(folderId)
                .orElseThrow(() -> new QuizFolderNotFoundException(folderId));
        if (!folder.isOwnedBy(memberId)) {
            throw new QuizFolderAccessDeniedException();
        }
        return folder;
    }
}
