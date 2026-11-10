package kr.moondeuk.api.review.quiz.application;

import kr.moondeuk.api.review.reviewcard.application.ReviewCardService;

import kr.moondeuk.api.review.quiz.application.dto.FolderQuizzes;
import kr.moondeuk.api.review.quiz.application.dto.QuizDetail;
import kr.moondeuk.api.review.quiz.domain.Quiz;
import kr.moondeuk.api.review.quiz.domain.QuizCommand;
import kr.moondeuk.api.review.quiz.domain.QuizFolder;
import kr.moondeuk.api.review.quiz.exception.QuizFolderAccessDeniedException;
import kr.moondeuk.api.review.quiz.exception.QuizFolderNotFoundException;
import kr.moondeuk.api.review.quiz.exception.QuizNotFoundException;
import kr.moondeuk.api.review.quiz.repository.QuizFolderRepository;
import kr.moondeuk.api.review.reviewcard.domain.ReviewCard;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.List;
import java.util.Map;

@Service
@RequiredArgsConstructor
public class QuizService {

    private final QuizFolderRepository folderRepository;
    private final ReviewCardService reviewCardService;

    public QuizDetail addQuiz(String memberId, String folderId, String question, String answer) {
        QuizFolder folder = loadOwnedFolder(memberId, folderId);
        folder.requireNotGenerating();
        Quiz quiz = folder.addQuiz(new QuizCommand(question, answer));
        folderRepository.save(folder);
        // 추가된 퀴즈는 즉시 복습 대상 — 카드 생성 연계 (UC-15, FR-QUIZ-07)
        Instant now = Instant.now();
        reviewCardService.initializeCard(quiz.getId(), now);
        // 방금 만든 카드의 상태는 알고 있다 — 재조회 없이 그대로 응답에 싣는다
        return new QuizDetail(quiz, null, now);
    }

    public FolderQuizzes getQuizzes(String memberId, String folderId) {
        QuizFolder folder = loadOwnedFolder(memberId, folderId);
        List<String> quizIds = folder.getQuizzes().stream().map(Quiz::getId).toList();
        Map<String, ReviewCard> cards = reviewCardService.findCards(quizIds);
        List<QuizDetail> quizzes = folder.getQuizzes().stream()
                .map(quiz -> QuizDetail.of(quiz, cards.get(quiz.getId())))
                .toList();
        return new FolderQuizzes(folder, quizzes);
    }

    public QuizDetail getQuiz(String memberId, String folderId, String quizId) {
        QuizFolder folder = loadOwnedFolder(memberId, folderId);
        // 삭제된 퀴즈는 폴더 재구성 단계에서 이미 빠져 있어 404가 된다
        Quiz quiz = folder.getQuiz(quizId)
                .orElseThrow(() -> new QuizNotFoundException(quizId));
        return QuizDetail.of(quiz, reviewCardService.findCard(quizId).orElse(null));
    }

    public QuizDetail editQuiz(String memberId, String folderId, String quizId,
                               String question, String answer) {
        if (question == null && answer == null) {
            throw new IllegalArgumentException("question과 answer 중 최소 하나는 포함해야 합니다.");
        }
        QuizFolder folder = loadOwnedFolder(memberId, folderId);
        folder.requireNotGenerating();
        if (question != null) {
            folder.editQuizQuestion(quizId, question);
        }
        if (answer != null) {
            folder.editQuizAnswer(quizId, answer);
        }
        folderRepository.save(folder);
        Quiz quiz = folder.getQuiz(quizId)
                .orElseThrow(() -> new QuizNotFoundException(quizId));
        return QuizDetail.of(quiz, reviewCardService.findCard(quizId).orElse(null));
    }

    public void deleteQuiz(String memberId, String folderId, String quizId) {
        QuizFolder folder = loadOwnedFolder(memberId, folderId);
        folder.requireNotGenerating();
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
