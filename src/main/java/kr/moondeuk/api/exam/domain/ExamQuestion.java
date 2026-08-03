package kr.moondeuk.api.exam.domain;

import kr.moondeuk.api.exam.exception.InvalidChoiceException;
import kr.moondeuk.api.exam.exception.QuestionAlreadyAnsweredException;
import lombok.Getter;

import java.util.List;

@Getter
public class ExamQuestion {
    String quizId;
    int order;
    String question;
    List<String> choices;
    int answerNumber;        // 정답 보기 번호(choices 의 0-based 인덱스)
    String sourceRef;
    Integer selectedNumber;  // 선택한 보기 번호. null = 미응답

    private ExamQuestion(String quizId, int order, String question, List<String> choices,
                         int answerNumber, String sourceRef, Integer selectedNumber) {
        this.quizId = quizId;
        this.order = order;
        this.question = question;
        this.choices = choices;
        this.answerNumber = answerNumber;
        this.sourceRef = sourceRef;
        this.selectedNumber = selectedNumber;
    }

    static ExamQuestion create(SourceQuiz src, int order) {
        return new ExamQuestion(src.quizId(), order, src.question(),
                src.choices(), src.answerNumber(), src.sourceRef(), null);
    }

    public static ExamQuestion reconstitute(String quizId, int order, String question,
                                            List<String> choices, int answerNumber, String sourceRef,
                                            Integer selectedNumber) {
        return new ExamQuestion(quizId, order, question, choices, answerNumber, sourceRef, selectedNumber);
    }

    void select(int selectedNumber) {
        if (isAnswered()) {
            throw new QuestionAlreadyAnsweredException(quizId);
        }
        validate(selectedNumber);
        this.selectedNumber = selectedNumber;
    }

    private void validate(int selectedNumber) {
        if (selectedNumber < 0 || selectedNumber >= choices.size()) {
            throw new InvalidChoiceException(quizId, String.valueOf(selectedNumber));
        }
    }

    void clearSelection() {
        this.selectedNumber = null;
    }

    public boolean isAnswered() {
        return selectedNumber != null;
    }

    public boolean isCorrect() {
        return selectedNumber != null && selectedNumber == answerNumber;
    }

    // 정답 텍스트 — 보기 번호로 해석(응답은 지금처럼 텍스트로 내려준다)
    public String getAnswer() {
        return (answerNumber >= 0 && answerNumber < choices.size()) ? choices.get(answerNumber) : null;
    }

    // 선택한 보기 텍스트 — 미응답이면 null
    public String getSelectedChoice() {
        return (selectedNumber != null && selectedNumber >= 0 && selectedNumber < choices.size())
                ? choices.get(selectedNumber) : null;
    }
}
