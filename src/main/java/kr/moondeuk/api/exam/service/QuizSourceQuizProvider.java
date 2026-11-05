package kr.moondeuk.api.exam.service;

import kr.moondeuk.api.exam.domain.SourceQuiz;
import kr.moondeuk.api.review.quiz.domain.QuizFolder;
import kr.moondeuk.api.review.quiz.repository.QuizFolderRepository;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

// 모의고사 생성 소스 어댑터: 선택한 폴더의 퀴즈와 "생성 시점에 저장된 객관식 보기"를 읽어
// SourceQuiz 로 넘긴다. 보기는 여기서 스냅샷되어 exam_question_choices 로 복사된다(재생성 없음).
// 활성 여부는 보지 않는다(DEV-344) — 활성 토글은 FSRS 복습 큐 제외 용도이고,
// 모의고사는 사용자가 명시적으로 폴더를 고르므로 비활성 폴더/퀴즈도 출제한다.
@Component
public class QuizSourceQuizProvider implements SourceQuizPort {

    private final QuizFolderRepository folderRepository;

    public QuizSourceQuizProvider(QuizFolderRepository folderRepository) {
        this.folderRepository = folderRepository;
    }

    @Override
    public ExamSource fetchQuizzes(String ownerId, List<String> folderIds) {
        List<String> folderNames = new ArrayList<>();
        List<SourceQuiz> sourceQuizzes = new ArrayList<>();

        for (String folderId : folderIds) {
            folderRepository.findById(folderId)
                    .filter(folder -> folder.isOwnedBy(ownerId))
                    // 생성 중 폴더(DEV-694)는 문항이 아직 붙는 중 — 일부 문항만으로 출제하지 않는다
                    .filter(folder -> !folder.isGenerating())
                    .ifPresent(folder -> collect(folder, folderNames, sourceQuizzes));
        }

        return new ExamSource(folderNames, sourceQuizzes);
    }

    // 보기 없는 퀴즈만 제외한다(객관식 출제 불가 — 생성 정책상 없어야 하지만 방어).
    // sourceRef 는 퀴즈의 생성 원본 소스 이름(DEV-373) — 폴더명은 실제 출처가 아니고 개명하면
    // 스냅샷과 어긋나던 값이라, 출처 미기록 구퀴즈의 폴백으로만 쓴다.
    private void collect(QuizFolder folder, List<String> folderNames, List<SourceQuiz> sourceQuizzes) {
        folderNames.add(folder.getName());
        folder.getQuizzes().stream()
                .filter(quiz -> !quiz.getChoices().isEmpty())
                .forEach(quiz -> sourceQuizzes.add(new SourceQuiz(
                        quiz.getId(), quiz.getQuestion(), quiz.getChoices(),
                        quiz.getAnswerNumber(),
                        quiz.getSourceName() != null ? quiz.getSourceName() : folder.getName())));
    }
}
