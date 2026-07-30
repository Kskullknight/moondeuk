package kr.moondeuk.api.review.quiz.repository;

import jakarta.persistence.CollectionTable;
import jakarta.persistence.Column;
import jakarta.persistence.ElementCollection;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.OrderColumn;
import jakarta.persistence.Table;
import kr.moondeuk.api.review.quiz.domain.Quiz;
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

    @Column(name = "created_at", nullable = false, updatable = false)
    Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    Instant updatedAt;

    protected QuizJpaEntity() {
    }

    QuizJpaEntity(String id, String question, List<String> choices, int answerNumber,
                  boolean active, Instant createdAt, Instant updatedAt) {
        this.id = id;
        this.question = question;
        this.choices = choices == null ? new ArrayList<>() : new ArrayList<>(choices);
        this.answerNumber = answerNumber;
        this.active = active;
        this.deleted = false;
        this.createdAt = createdAt;
        this.updatedAt = updatedAt;
    }

    static QuizJpaEntity from(Quiz quiz) {
        return new QuizJpaEntity(quiz.getId(), quiz.getQuestion(), quiz.getChoices(), quiz.getAnswerNumber(),
                quiz.isActive(), quiz.getCreatedAt(), quiz.getUpdatedAt());
    }

    // folderId는 FK를 소유한 폴더 엔티티가 넘겨준다
    Quiz toQuiz(String folderId) {
        return Quiz.reconstitute(id, folderId, question, choices, answerNumber, active, createdAt, updatedAt);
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
