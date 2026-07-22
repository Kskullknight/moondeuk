package kr.moondeuk.api.review.repository;

import kr.moondeuk.api.review.domain.Quiz;
import kr.moondeuk.api.review.domain.QuizFolder;
import org.springframework.stereotype.Repository;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

@Repository
public class QuizFolderRepositoryImpl implements QuizFolderRepository {

    private final QuizFolderJpaRepository jpa;

    public QuizFolderRepositoryImpl(QuizFolderJpaRepository jpa) {
        this.jpa = jpa;
    }

    @Override
    public QuizFolder save(QuizFolder folder) {
        Optional<QuizFolderJpaEntity> existing = jpa.findById(folder.getId());
        if (existing.isPresent()) {
            QuizFolderJpaEntity managed = existing.get();
            managed.updateFrom(folder.getName(), folder.isActive(), folder.getUpdatedAt());
            applyQuizzes(managed, folder);
            jpa.save(managed);
        } else {
            jpa.save(toEntity(folder));
        }
        return folder;
    }

    @Override
    public Optional<QuizFolder> findById(String folderId) {
        return jpa.findById(folderId).map(QuizFolderRepositoryImpl::toDomain);
    }

    // 퀴즈 컬렉션을 도메인 상태에 맞춰 in-place 반영한다(수정·삭제·추가) — 전체 delete+reinsert 방지
    private static void applyQuizzes(QuizFolderJpaEntity managed, QuizFolder folder) {
        Map<String, Quiz> domainById = folder.getQuizzes().stream()
                .collect(Collectors.toMap(Quiz::getId, Function.identity()));

        managed.quizzes.removeIf(q -> !domainById.containsKey(q.id));

        Set<String> managedIds = new HashSet<>();
        for (QuizJpaEntity q : managed.quizzes) {
            Quiz domainQuiz = domainById.get(q.id);
            q.updateFrom(domainQuiz.getQuestion(), domainQuiz.getAnswer(),
                    domainQuiz.isActive(), domainQuiz.getUpdatedAt());
            managedIds.add(q.id);
        }

        for (Quiz domainQuiz : folder.getQuizzes()) {
            if (!managedIds.contains(domainQuiz.getId())) {
                managed.quizzes.add(toEntity(domainQuiz));
            }
        }
    }

    private static QuizFolderJpaEntity toEntity(QuizFolder folder) {
        List<QuizJpaEntity> quizzes = folder.getQuizzes().stream()
                .map(QuizFolderRepositoryImpl::toEntity)
                .collect(Collectors.toCollection(ArrayList::new));
        return new QuizFolderJpaEntity(folder.getId(), folder.getOwnerId(), folder.getSourceType(),
                folder.getSourceId(), folder.getName(), folder.isActive(),
                folder.getCreatedAt(), folder.getUpdatedAt(), quizzes);
    }

    private static QuizJpaEntity toEntity(Quiz quiz) {
        return new QuizJpaEntity(quiz.getId(), quiz.getQuestion(), quiz.getAnswer(),
                quiz.isActive(), quiz.getCreatedAt(), quiz.getUpdatedAt());
    }

    private static QuizFolder toDomain(QuizFolderJpaEntity entity) {
        List<Quiz> quizzes = entity.quizzes.stream()
                .map(q -> Quiz.reconstitute(q.id, entity.id, q.question, q.answer,
                        q.active, q.createdAt, q.updatedAt))
                .toList();
        return QuizFolder.reconstitute(entity.id, entity.ownerId, entity.sourceType, entity.sourceId,
                entity.name, entity.active, entity.createdAt, entity.updatedAt, quizzes);
    }
}
