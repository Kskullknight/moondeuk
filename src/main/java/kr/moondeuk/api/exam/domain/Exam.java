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
                              List<QuizSnapshot> snapshots, Shuffler shuffler) {
        if (snapshots.isEmpty()) {
            throw new EmptyExamCreationException();
        }
        List<QuizSnapshot> shuffled = shuffler.shuffle(snapshots);
        List<ExamQuestion> questions = new ArrayList<>();
        for (int order = 0; order < shuffled.size(); order++) {
            questions.add(ExamQuestion.snapshot(shuffled.get(order), order));
        }
        Instant now = Instant.now();
        return new Exam(UUID.randomUUID().toString(), ownerId, name,
                ExamStatus.IN_PROGRESS, folderCount, now, now, questions);
    }

    public static Exam reconstitute(String id, String ownerId, String name, ExamStatus status,
                                    int folderCount, Instant createdAt, Instant lastActivityAt,
                                    List<ExamQuestion> questions) {
        return new Exam(id, ownerId, name, status, folderCount, createdAt, lastActivityAt, questions);
    }

    public int answeredCount() {
        return (int) questions.stream().filter(ExamQuestion::isAnswered).count();
    }

    public ExamResult complete() {
        this.status = ExamStatus.COMPLETED;
        this.lastActivityAt = Instant.now();
        return ExamResult.from(this);
    }

    public void answer(String quizId, String selectedChoice) {
        if (status == ExamStatus.COMPLETED) {
            throw new ExamAlreadyCompletedException(id);
        }
        ExamQuestion question = questions.stream()
                .filter(q -> q.getQuizId().equals(quizId))
                .findFirst()
                .orElseThrow(() -> new ExamQuestionNotFoundException(quizId));
        question.select(selectedChoice);
        this.lastActivityAt = Instant.now();
    }

    public void restart() {
        questions.forEach(ExamQuestion::clearSelection);
        this.status = ExamStatus.IN_PROGRESS;
        this.lastActivityAt = Instant.now();
    }
}
