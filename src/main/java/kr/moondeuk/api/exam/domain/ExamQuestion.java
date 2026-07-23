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
    String answer;
    String sourceRef;
    String selectedChoice; // nullable = 미응답

    private ExamQuestion(String quizId, int order, String question, List<String> choices,
                         String answer, String sourceRef, String selectedChoice) {
        this.quizId = quizId;
        this.order = order;
        this.question = question;
        this.choices = choices;
        this.answer = answer;
        this.sourceRef = sourceRef;
        this.selectedChoice = selectedChoice;
    }

    static ExamQuestion create(SourceQuiz src, int order) {
        return new ExamQuestion(src.quizId(), order, src.question(),
                src.choices(), src.answer(), src.sourceRef(), null);
    }

    public static ExamQuestion reconstitute(String quizId, int order, String question,
                                            List<String> choices, String answer, String sourceRef,
                                            String selectedChoice) {
        return new ExamQuestion(quizId, order, question, choices, answer, sourceRef, selectedChoice);
    }

    void select(String selectedChoice) {
        if (isAnswered()) {
            throw new QuestionAlreadyAnsweredException(quizId);
        }
        validate(selectedChoice);
        this.selectedChoice = selectedChoice;
    }

    private void validate(String selectedChoice) {
        if (selectedChoice == null || !choices.contains(selectedChoice)) {
            throw new InvalidChoiceException(quizId, selectedChoice);
        }
    }

    void clearSelection() {
        this.selectedChoice = null;
    }

    public boolean isAnswered() {
        return selectedChoice != null;
    }

    public boolean isCorrect() {
        return selectedChoice != null && selectedChoice.equals(answer);
    }
}
