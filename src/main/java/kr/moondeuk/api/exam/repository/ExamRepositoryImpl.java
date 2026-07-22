package kr.moondeuk.api.exam.repository;

import kr.moondeuk.api.exam.domain.Exam;
import kr.moondeuk.api.exam.domain.ExamQuestion;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Collectors;

@Repository
public class ExamRepositoryImpl implements ExamRepository {
    private final ExamJpaRepository jpa;

    public ExamRepositoryImpl(ExamJpaRepository jpa) {
        this.jpa = jpa;
    }

    @Override
    public Exam save(Exam exam) {
        Optional<ExamJpaEntity> existing = jpa.findById(exam.getId());
        if (existing.isPresent()) {
            // in-place 업데이트: 컬렉션 행을 유지하고 스칼라 필드 + selectedChoice만 변경
            ExamJpaEntity managed = existing.get();
            managed.updateFrom(exam.getStatus(), exam.getLastActivityAt());

            Map<String, ExamQuestion> domainByQuizId = exam.getQuestions().stream()
                    .collect(Collectors.toMap(ExamQuestion::getQuizId, Function.identity()));
            for (ExamQuestionJpaEntity q : managed.questions) {
                ExamQuestion domainQ = domainByQuizId.get(q.quizId);
                if (domainQ != null) {
                    q.applySelectedChoice(domainQ.getSelectedChoice());
                }
            }
            jpa.save(managed);
        } else {
            jpa.save(toEntity(exam));
        }
        return exam;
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
                        q.getChoices(), q.getAnswer(), q.getSourceRef(), q.getSelectedChoice()))
                .toList();
        return new ExamJpaEntity(e.getId(), e.getOwnerId(), e.getName(), e.getStatus(),
                e.getFolderCount(), e.getCreatedAt(), e.getLastActivityAt(), qs);
    }

    private static Exam toDomain(ExamJpaEntity e) {
        List<ExamQuestion> qs = e.questions.stream()
                .map(q -> ExamQuestion.reconstitute(q.quizId, q.questionOrder, q.question,
                        q.choices, q.answer, q.sourceRef, q.selectedChoice))
                .toList();
        return Exam.reconstitute(e.id, e.ownerId, e.name, e.status, e.folderCount,
                e.createdAt, e.lastActivityAt, qs);
    }
}
