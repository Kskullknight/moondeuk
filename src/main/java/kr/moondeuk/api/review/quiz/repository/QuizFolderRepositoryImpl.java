package kr.moondeuk.api.review.quiz.repository;

import kr.moondeuk.api.review.quiz.domain.Quiz;
import kr.moondeuk.api.review.quiz.domain.QuizFolder;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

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
            QuizFolderJpaEntity folderEntity = existing.get();
            folderEntity.updateFrom(folder.getName(), folder.isActive(), folder.getUpdatedAt());
            applyQuizzes(folderEntity, folder);
            jpa.save(folderEntity);
        } else {
            jpa.save(QuizFolderJpaEntity.from(folder));
        }
        return folder;
    }

    @Override
    public Optional<QuizFolder> findById(String folderId) {
        return jpa.findById(folderId)
                .filter(folderEntity -> !folderEntity.deleted)
                .map(QuizFolderJpaEntity::toQuizFolder);
    }

    @Override
    public List<QuizFolder> findAllByMemberId(String memberId) {
        return jpa.findAllActiveByMemberId(memberId).stream()
                .map(QuizFolderJpaEntity::toQuizFolder)
                .toList();
    }

    // markDeleted()가 lazy quizzes 컬렉션을 순회하므로 세션이 필요하다.
    // 서비스에서 호출되는 경우 REQUIRED 전파로 상위 트랜잭션에 합류하므로 이중 경계가 발생하지 않는다.
    // 테스트 헬퍼 등 서비스를 거치지 않는 직접 호출자도 안전하게 동작하도록 유지한다.
    @Override
    @Transactional
    public void delete(QuizFolder folder) {
        jpa.findById(folder.getId()).ifPresent(folderEntity -> {
            folderEntity.markDeleted();
            jpa.save(folderEntity);
        });
    }

    // 퀴즈 컬렉션을 도메인 상태에 맞춰 in-place 반영한다(수정·삭제·추가).
    // 도메인에서 빠진 퀴즈는 soft-delete(FR-QUIZ-11) — 복습 이력이 quiz_id를 참조하므로 행을 지우지 않는다.
    private static void applyQuizzes(QuizFolderJpaEntity folderEntity, QuizFolder folder) {
        Map<String, Quiz> quizById = folder.getQuizzes().stream()
                .collect(Collectors.toMap(Quiz::getId, Function.identity()));

        Set<String> quizEntityIds = new HashSet<>();
        for (QuizJpaEntity quizEntity : folderEntity.quizzes) {
            quizEntityIds.add(quizEntity.id);
            if (quizEntity.deleted) {
                continue;
            }
            Quiz quiz = quizById.get(quizEntity.id);
            if (quiz == null) {
                quizEntity.markDeleted();
                continue;
            }
            quizEntity.updateFrom(quiz.getQuestion(), quiz.getChoices(), quiz.getAnswerNumber(),
                    quiz.isActive(), quiz.getUpdatedAt());
        }

        for (Quiz quiz : folder.getQuizzes()) {
            if (!quizEntityIds.contains(quiz.getId())) {
                folderEntity.quizzes.add(QuizJpaEntity.from(quiz));
            }
        }
    }
}
