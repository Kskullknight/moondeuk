package kr.moondeuk.api.review.quiz.repository;

import jakarta.persistence.CollectionTable;
import jakarta.persistence.Column;
import jakarta.persistence.Convert;
import jakarta.persistence.ElementCollection;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.OrderColumn;
import jakarta.persistence.Table;
import kr.moondeuk.api.review.quiz.domain.Quiz;
import kr.moondeuk.api.review.quiz.domain.SourceType;
import org.hibernate.annotations.BatchSize;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

@Entity
@Table(name = "quiz")
public class QuizJpaEntity {

    @Id
    @Column(name = "quiz_id")
    String id;

    @Column(nullable = false, columnDefinition = "TEXT")
    String question;

    // 객관식 보기 (DEV-245): 생성 시 만든 보기를 그대로 보존한다.
    // exam_question_choices 와 동일한 @ElementCollection + @OrderColumn 패턴.
    @ElementCollection
    @CollectionTable(name = "quiz_choices",
            joinColumns = @JoinColumn(name = "quiz_id"))
    @OrderColumn(name = "choice_order")
    @Column(name = "choice", length = 2000)
    @BatchSize(size = 100) // 문항별 보기 컬렉션 N+1 방지
    List<String> choices;

    // 정답 보기 번호(choices 의 0-based 인덱스). 정답 텍스트는 choices[answer_number] 로 해석.
    @Column(name = "answer_number", nullable = false)
    int answerNumber;

    @Column(nullable = false)
    boolean active;

    // soft-delete (FR-QUIZ-11): 복습 이력이 quiz_id를 참조하므로 행을 지우지 않는다
    @Column(name = "is_deleted", nullable = false)
    boolean deleted;

    // 생성 원본 소스 스냅샷(DEV-373). V18 이전 퀴즈는 null(복수 소스 폴더는 소급 불가).
    @Column(name = "source_file_id", length = 36)
    String sourceFileId;

    @Column(name = "source_name", length = 1024)
    String sourceName;

    @Enumerated(EnumType.STRING)
    @Column(name = "source_type", length = 20)
    SourceType sourceType;

    // 리포트 메타(DEV-626, V18) — 생성 시점에만 채우고 수정 경로(updateFrom)는 건드리지 않는다. 그 외 경로·기존 행은 null.
    @Column(name = "topic_id", length = 36)
    String topicId;

    @Column(name = "concept_id", length = 36)
    String conceptId;

    @Column(name = "evidence_sentence", columnDefinition = "TEXT")
    String evidenceSentence;

    // 근거 쪽수(DEV-628, V19) — 오름차순 쪽수를 쉼표로 이은 문자열("3,4"). 빈 목록은 "" 로 저장해 NULL(메타 없음)과 구분한다
    @Convert(converter = EvidencePagesConverter.class)
    @Column(name = "evidence_pages", length = 1000)
    List<Integer> evidencePages;

    @Column(name = "created_at", nullable = false, updatable = false)
    Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    Instant updatedAt;

    protected QuizJpaEntity() {
    }

    QuizJpaEntity(String id, String question, List<String> choices, int answerNumber,
                  boolean active, String sourceFileId, String sourceName, SourceType sourceType,
                  String topicId, String conceptId, String evidenceSentence, List<Integer> evidencePages,
                  Instant createdAt, Instant updatedAt) {
        this.id = id;
        this.question = question;
        this.choices = choices == null ? new ArrayList<>() : new ArrayList<>(choices);
        this.answerNumber = answerNumber;
        this.active = active;
        this.deleted = false;
        this.sourceFileId = sourceFileId;
        this.sourceName = sourceName;
        this.sourceType = sourceType;
        this.topicId = topicId;
        this.conceptId = conceptId;
        this.evidenceSentence = evidenceSentence;
        this.evidencePages = evidencePages;
        this.createdAt = createdAt;
        this.updatedAt = updatedAt;
    }

    static QuizJpaEntity from(Quiz quiz) {
        return new QuizJpaEntity(quiz.getId(), quiz.getQuestion(), quiz.getChoices(), quiz.getAnswerNumber(),
                quiz.isActive(), quiz.getSourceFileId(), quiz.getSourceName(), quiz.getSourceType(),
                quiz.getTopicId(), quiz.getConceptId(), quiz.getEvidenceSentence(), quiz.getEvidencePages(),
                quiz.getCreatedAt(), quiz.getUpdatedAt());
    }

    // folderId는 FK를 소유한 폴더 엔티티가 넘겨준다
    Quiz toQuiz(String folderId) {
        return Quiz.reconstitute(id, folderId, question, choices, answerNumber, active,
                sourceFileId, sourceName, sourceType, topicId, conceptId, evidenceSentence, evidencePages,
                createdAt, updatedAt);
    }

    /** 관리 엔티티를 도메인 상태로 in-place 업데이트한다. 보기는 정답 수정으로 내용이 바뀔 수 있다(DEV-340). */
    void updateFrom(String question, List<String> choices, int answerNumber, boolean active, Instant updatedAt) {
        this.question = question;
        if (!this.choices.equals(choices)) {
            this.choices.clear();
            this.choices.addAll(choices);
        }
        this.answerNumber = answerNumber;
        this.active = active;
        this.updatedAt = updatedAt;
    }

    void markDeleted() {
        this.deleted = true;
    }

    public String getId() {
        return id;
    }
}
