package kr.moondeuk.api.exam.domain;

import kr.moondeuk.api.exam.exception.EmptyExamCreationException;
import kr.moondeuk.api.exam.exception.ExamAlreadyCompletedException;
import kr.moondeuk.api.exam.exception.ExamQuestionNotFoundException;
import lombok.Getter;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

@Getter
public class Exam {
    String id;
    String ownerId;
    String name;
    ExamStatus status;
    int folderCount;
    Instant createdAt;
    Instant lastActivityAt;
    List<ExamQuestion> questions;

    private Exam(String id, String ownerId, String name, ExamStatus status, int folderCount,
                 Instant createdAt, Instant lastActivityAt, List<ExamQuestion> questions) {
        this.id = id;
        this.ownerId = ownerId;
        this.name = name;
        this.status = status;
        this.folderCount = folderCount;
        this.createdAt = createdAt;
        this.lastActivityAt = lastActivityAt;
        this.questions = questions;
    }

    // TODO: UUID V7로 변경해야함
    public static Exam create(String ownerId, int folderCount, String name,
                              List<SourceQuiz> sourceQuizzes, Shuffler shuffler) {

        validateNotEmpty(sourceQuizzes);

        List<ExamQuestion> questions = createShuffledQuestions(sourceQuizzes, shuffler);

        Instant now = Instant.now();
        return new Exam(UUID.randomUUID().toString(), ownerId, name,
                ExamStatus.IN_PROGRESS, folderCount, now, now, questions);
    }

    private static void validateNotEmpty(List<SourceQuiz> sourceQuizzes) {
        if (sourceQuizzes.isEmpty()) {
            throw new EmptyExamCreationException();
        }
    }

    private static List<ExamQuestion> createShuffledQuestions(List<SourceQuiz> sourceQuizzes, Shuffler shuffler) {
        List<SourceQuiz> shuffled = shuffler.shuffle(sourceQuizzes);
        List<ExamQuestion> questions = new ArrayList<>();
        for (int order = 0; order < shuffled.size(); order++) {
            questions.add(ExamQuestion.create(shuffled.get(order), order));
        }
        return questions;
    }

    public static Exam reconstitute(String id, String ownerId, String name, ExamStatus status,
                                    int folderCount, Instant createdAt, Instant lastActivityAt,
                                    List<ExamQuestion> questions) {
        return new Exam(id, ownerId, name, status, folderCount, createdAt, lastActivityAt, questions);
    }

    public int answeredCount() {
        return (int) questions.stream().filter(ExamQuestion::isAnswered).count();
    }

    public AnswerFeedback answer(String quizId, String selectedChoice) {
        validateExamInProgress();
        ExamQuestion question = recordAnswer(quizId, selectedChoice);
        completeIfAllAnswered();
        updateLastActivity();
        return AnswerFeedback.of(question, isCompleted());
    }

    private ExamQuestion recordAnswer(String quizId, String selectedChoice) {
        ExamQuestion question = findQuestion(quizId);
        question.select(selectedChoice);
        return question;
    }

    private ExamQuestion findQuestion(String quizId) {
        return questions.stream()
                .filter(q -> q.getQuizId().equals(quizId))
                .findFirst()
                .orElseThrow(() -> new ExamQuestionNotFoundException(quizId));
    }

    private void completeIfAllAnswered() {
        if (answeredCount() == questions.size()) {
            this.status = ExamStatus.COMPLETED;
        }
    }

    public boolean isCompleted() {
        return status == ExamStatus.COMPLETED;
    }

    private void updateLastActivity() {
        this.lastActivityAt = Instant.now();
    }

    private void validateExamInProgress() {
        if (status == ExamStatus.COMPLETED) {
            throw new ExamAlreadyCompletedException(id);
        }
    }

    public void restart() {
        clearQuestionSelection();
        this.status = ExamStatus.IN_PROGRESS;
        updateLastActivity();
    }

    private void clearQuestionSelection() {
        questions.forEach(ExamQuestion::clearSelection);
    }

}
