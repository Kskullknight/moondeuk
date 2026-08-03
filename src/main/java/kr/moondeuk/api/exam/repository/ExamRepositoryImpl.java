package kr.moondeuk.api.exam.repository;

import kr.moondeuk.api.exam.domain.Exam;
import kr.moondeuk.api.exam.domain.ExamQuestion;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Collectors;

@Repository
@RequiredArgsConstructor
public class ExamRepositoryImpl implements ExamRepository {
    private final ExamJpaRepository jpa;

    @Override
    public Exam save(Exam exam) {
        jpa.findById(exam.getId())
                .ifPresentOrElse(
                        examEntity -> applyChanges(examEntity, exam),
                        () -> jpa.save(toEntity(exam)));
        return exam;
    }

    // in-place 업데이트: 컬렉션 행을 유지하고 스칼라 필드 + selectedChoice만 변경
    private void applyChanges(ExamJpaEntity examEntity, Exam exam) {
        examEntity.updateFrom(exam.getStatus(), exam.getLastActivityAt());
        applyAnswers(examEntity, exam);
        jpa.save(examEntity);
    }

    private void applyAnswers(ExamJpaEntity examEntity, Exam exam) {
        Map<String, ExamQuestion> domainByQuizId = exam.getQuestions().stream()
                .collect(Collectors.toMap(ExamQuestion::getQuizId, Function.identity()));
        for (ExamQuestionJpaEntity questionEntity : examEntity.questions) {
            ExamQuestion domainQuestion = domainByQuizId.get(questionEntity.quizId);
            if (domainQuestion != null) {
                questionEntity.applySelectedNumber(domainQuestion.getSelectedNumber());
            }
        }
    }

    @Override
    public Optional<Exam> findById(String id) {
        return jpa.findById(id).map(ExamRepositoryImpl::toDomain);
    }

    @Override
    public List<Exam> findByOwnerId(String ownerId) {
        return jpa.findByOwnerId(ownerId).stream().map(ExamRepositoryImpl::toDomain).toList();
    }

    @Override
    public void deleteById(String id) {
        jpa.deleteById(id);
    }

    private static ExamJpaEntity toEntity(Exam e) {
        List<ExamQuestionJpaEntity> qs = e.getQuestions().stream()
                .map(q -> new ExamQuestionJpaEntity(q.getQuizId(), q.getOrder(), q.getQuestion(),
                        q.getChoices(), q.getAnswerNumber(), q.getSourceRef(), q.getSelectedNumber()))
                .toList();
        return new ExamJpaEntity(e.getId(), e.getOwnerId(), e.getName(), e.getStatus(),
                e.getFolderCount(), e.getCreatedAt(), e.getLastActivityAt(), qs);
    }

    private static Exam toDomain(ExamJpaEntity e) {
        List<ExamQuestion> qs = e.questions.stream()
                .map(q -> ExamQuestion.reconstitute(q.quizId, q.questionOrder, q.question,
                        q.choices, q.answerNumber, q.sourceRef, q.selectedNumber))
                .toList();
        return Exam.reconstitute(e.id, e.ownerId, e.name, e.status, e.folderCount,
                e.createdAt, e.lastActivityAt, qs);
    }
}
