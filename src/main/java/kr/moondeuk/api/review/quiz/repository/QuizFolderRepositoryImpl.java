package kr.moondeuk.api.review.quiz.repository;

import kr.moondeuk.api.review.quiz.domain.Quiz;
import kr.moondeuk.api.review.quiz.domain.QuizFolder;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

@Repository
public class QuizFolderRepositoryImpl implements QuizFolderRepository, GeneratingFolderRepository {

    private static final EvidencePagesConverter EVIDENCE_PAGES = new EvidencePagesConverter();

    private final QuizFolderJpaRepository jpa;

    @PersistenceContext
    private EntityManager entityManager;

    public QuizFolderRepositoryImpl(QuizFolderJpaRepository jpa) {
        this.jpa = jpa;
    }

    @Override
    public QuizFolder save(QuizFolder folder) {
        Optional<QuizFolderJpaEntity> existing = jpa.findById(folder.getId());
        if (existing.isPresent()) {
            QuizFolderJpaEntity folderEntity = existing.get();
            folderEntity.updateFrom(folder.getName(), folder.isActive(), folder.getPurpose(), folder.getUpdatedAt());
            applyQuizzes(folderEntity, folder);
            jpa.save(folderEntity);
        } else {
            jpa.save(QuizFolderJpaEntity.from(folder));
        }
        return folder;
    }

    // 소유자 경로용 — 리그 문제집(LEAGUE)은 없는 폴더로 본다(리그 v3)
    @Override
    public Optional<QuizFolder> findById(String folderId) {
        return findIncludingLeagueById(folderId).filter(folder -> !folder.isLeagueFolder());
    }

    @Override
    public Optional<QuizFolder> findIncludingLeagueById(String folderId) {
        if (folderId == null) {
            return Optional.empty();
        }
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

    @Override
    public RegenerationState regenerationState(String folderId) {
        List<Object[]> rows = jpa.findRegenerationState(folderId);
        if (rows.isEmpty()) {
            return new RegenerationState(null, null);
        }
        Object[] row = rows.get(0);
        return new RegenerationState(row[0] == null ? null : toInstant(row[0]), (String) row[1]);
    }

    @Override
    @Transactional
    public boolean claimRegeneration(String folderId, String jobId, Instant reportCompletedAt) {
        // 비교 기준도 UTC 벽시계 — markRegenerated 와 같은 직렬화
        return jpa.claimRegeneration(folderId, jobId,
                LocalDateTime.ofInstant(reportCompletedAt, ZoneOffset.UTC)) == 1;
    }

    @Override
    @Transactional
    public void releaseRegeneration(String folderId, String jobId) {
        jpa.releaseRegeneration(folderId, jobId);
    }

    @Override
    @Transactional
    public void markRegenerated(String folderId, Instant now) {
        // 저장값은 UTC 벽시계 — Timestamp.from 은 JVM 타임존으로 직렬화돼 KST 에서 쉬프트된다.
        jpa.markRegenerated(folderId, LocalDateTime.ofInstant(now, ZoneOffset.UTC));
    }

    // Hibernate 6 네이티브 쿼리는 timestamp 컬럼을 UTC 벽시계(LocalDateTime)로 돌려준다.
    private static Instant toInstant(Object column) {
        if (column instanceof Timestamp timestamp) {
            return timestamp.toInstant();
        }
        return ((LocalDateTime) column).toInstant(ZoneOffset.UTC);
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

    @Override
    @Transactional
    public void appendQuizzes(String folderId, List<Quiz> quizzes) {
        for (Quiz quiz : quizzes) {
            entityManager.createNativeQuery("INSERT INTO quiz (quiz_id, folder_id, question, answer_number, active, "
                            + "is_deleted, source_file_id, source_name, source_type, topic_id, concept_id, evidence_sentence, "
                            + "evidence_pages, created_at, updated_at) VALUES (:id, :folderId, :question, :answerNumber, "
                            + ":active, 0, :sourceFileId, :sourceName, :sourceType, :topicId, :conceptId, :evidenceSentence, "
                            + ":evidencePages, :createdAt, :updatedAt)")
                    .setParameter("id", quiz.getId())
                    .setParameter("folderId", folderId)
                    .setParameter("question", quiz.getQuestion())
                    .setParameter("answerNumber", quiz.getAnswerNumber())
                    .setParameter("active", quiz.isActive())
                    .setParameter("sourceFileId", quiz.getSourceFileId())
                    .setParameter("sourceName", quiz.getSourceName())
                    .setParameter("sourceType", quiz.getSourceType() == null ? null : quiz.getSourceType().name())
                    .setParameter("topicId", quiz.getTopicId())
                    .setParameter("conceptId", quiz.getConceptId())
                    .setParameter("evidenceSentence", quiz.getEvidenceSentence())
                    .setParameter("evidencePages", EVIDENCE_PAGES.convertToDatabaseColumn(quiz.getEvidencePages()))
                    .setParameter("createdAt", quiz.getCreatedAt())
                    .setParameter("updatedAt", quiz.getUpdatedAt())
                    .executeUpdate();
            List<String> choices = quiz.getChoices();
            for (int order = 0; order < choices.size(); order++) {
                entityManager.createNativeQuery("INSERT INTO quiz_choices (quiz_id, choice_order, choice) "
                                + "VALUES (:quizId, :order, :choice)")
                        .setParameter("quizId", quiz.getId())
                        .setParameter("order", order)
                        .setParameter("choice", choices.get(order))
                        .executeUpdate();
            }
        }
    }

    @Override
    @Transactional
    public boolean releaseGenerating(String folderId, String jobId) {
        return jpa.releaseGenerating(folderId, jobId) == 1;
    }

    @Override
    @Transactional
    public void rename(String folderId, String name) {
        jpa.rename(folderId, name, LocalDateTime.ofInstant(Instant.now(), ZoneOffset.UTC));
    }

    @Override
    @Transactional
    public void removeSources(String folderId, List<String> fileIds) {
        if (fileIds.isEmpty()) {
            return;
        }
        jpa.removeSources(folderId, fileIds);
    }
}
