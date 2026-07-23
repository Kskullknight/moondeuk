package kr.moondeuk.api.review.quiz.application;

import kr.moondeuk.api.review.reviewcard.application.ReviewCardService;

import kr.moondeuk.api.review.quiz.domain.Quiz;
import kr.moondeuk.api.review.quiz.domain.QuizCommand;
import kr.moondeuk.api.review.quiz.domain.QuizFolder;
import kr.moondeuk.api.review.quiz.exception.QuizFolderAccessDeniedException;
import kr.moondeuk.api.review.quiz.exception.QuizFolderNotFoundException;
import kr.moondeuk.api.review.quiz.exception.QuizNotFoundException;
import kr.moondeuk.api.review.quiz.repository.QuizFolderRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.time.Instant;

@Service
@RequiredArgsConstructor
public class QuizService {

    private final QuizFolderRepository folderRepository;
    private final ReviewCardService reviewCardService;

    public Quiz addQuiz(String memberId, String folderId, String question, String answer) {
        QuizFolder folder = loadOwnedFolder(memberId, folderId);
        Quiz quiz = folder.addQuiz(new QuizCommand(question, answer));
        folderRepository.save(folder);
        // 추가된 퀴즈는 즉시 복습 대상 — 카드 생성 연계 (UC-15, FR-QUIZ-07)
        reviewCardService.initializeCard(quiz.getId(), Instant.now());
        return quiz;
    }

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
