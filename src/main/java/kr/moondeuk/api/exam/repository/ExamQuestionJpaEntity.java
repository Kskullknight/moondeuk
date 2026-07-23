package kr.moondeuk.api.exam.repository;

import jakarta.persistence.*;
import org.hibernate.annotations.BatchSize;

import java.util.List;

@Entity
@Table(name = "exam_question")
class ExamQuestionJpaEntity {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    Long id;

    String quizId;
    @Column(name = "question_order")
    int questionOrder;
    @Column(length = 2000)
    String question;

    @ElementCollection
    @CollectionTable(name = "exam_question_choices",
            joinColumns = @JoinColumn(name = "exam_question_id"))
    @OrderColumn(name = "choice_order")
    @Column(name = "choice", length = 2000)
    @BatchSize(size = 100) // 문항별 보기 컬렉션 N+1 방지
    List<String> choices;

    @Column(length = 2000)
    String answer;
    @Column(length = 2000)
    String selectedChoice; // nullable
    String sourceRef;

    protected ExamQuestionJpaEntity() {}

    ExamQuestionJpaEntity(String quizId, int questionOrder, String question, List<String> choices,
                          String answer, String sourceRef, String selectedChoice) {
        this.quizId = quizId;
        this.questionOrder = questionOrder;
        this.question = question;
        this.choices = choices;
        this.answer = answer;
        this.sourceRef = sourceRef;
        this.selectedChoice = selectedChoice;
    }

    /** quizId 매칭 후 selectedChoice만 in-place 업데이트한다. (choices/answer는 불변) */
    void applySelectedChoice(String selectedChoice) {
        this.selectedChoice = selectedChoice;
    }
}
