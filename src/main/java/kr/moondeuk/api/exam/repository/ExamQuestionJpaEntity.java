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

    @Column(name = "answer_number")
    int answerNumber;        // 정답 보기 번호(choices 의 0-based 인덱스)
    @Column(name = "selected_number")
    Integer selectedNumber;  // 선택한 보기 번호. nullable = 미응답
    String sourceRef;

    protected ExamQuestionJpaEntity() {}

    ExamQuestionJpaEntity(String quizId, int questionOrder, String question, List<String> choices,
                          int answerNumber, String sourceRef, Integer selectedNumber) {
        this.quizId = quizId;
        this.questionOrder = questionOrder;
        this.question = question;
        this.choices = choices;
        this.answerNumber = answerNumber;
        this.sourceRef = sourceRef;
        this.selectedNumber = selectedNumber;
    }

    /** quizId 매칭 후 selectedNumber만 in-place 업데이트한다. (choices/answerNumber는 불변) */
    void applySelectedNumber(Integer selectedNumber) {
        this.selectedNumber = selectedNumber;
    }
}
