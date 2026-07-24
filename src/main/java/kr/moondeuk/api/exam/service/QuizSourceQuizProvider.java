package kr.moondeuk.api.exam.service;

import kr.moondeuk.api.exam.domain.SourceQuiz;
import kr.moondeuk.api.review.quiz.domain.QuizFolder;
import kr.moondeuk.api.review.quiz.repository.QuizFolderRepository;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

// 모의고사 생성 소스 어댑터: 선택한 폴더의 활성 퀴즈와 "생성 시점에 저장된 객관식 보기"를 읽어
// SourceQuiz 로 넘긴다. 보기는 여기서 스냅샷되어 exam_question_choices 로 복사된다(재생성 없음).
@Component
public class QuizSourceQuizProvider implements SourceQuizPort {

    private final QuizFolderRepository folderRepository;

    public QuizSourceQuizProvider(QuizFolderRepository folderRepository) {
        this.folderRepository = folderRepository;
    }

    @Override
    public ExamSource fetchActiveQuizzes(String ownerId, List<String> folderIds) {
        List<String> folderNames = new ArrayList<>();
        List<SourceQuiz> sourceQuizzes = new ArrayList<>();

        for (String folderId : folderIds) {
            folderRepository.findById(folderId)
                    .filter(folder -> folder.isOwnedBy(ownerId))
                    .ifPresent(folder -> collect(folder, folderNames, sourceQuizzes));
        }

        return new ExamSource(folderNames, sourceQuizzes);
    }

    // 객관식 보기가 있는 활성 퀴즈만 모의고사 문항 후보로 삼는다(보기 없는 퀴즈는 객관식 출제 불가).
    private void collect(QuizFolder folder, List<String> folderNames, List<SourceQuiz> sourceQuizzes) {
        folderNames.add(folder.getName());
        folder.getQuizzes().stream()
                .filter(quiz -> quiz.isActive() && !quiz.getChoices().isEmpty())
                .forEach(quiz -> sourceQuizzes.add(new SourceQuiz(
                        quiz.getId(), quiz.getQuestion(), quiz.getChoices(),
                        quiz.getAnswerNumber(), folder.getName())));
    }
}
