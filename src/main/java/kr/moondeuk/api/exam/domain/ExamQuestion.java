package kr.moondeuk.api.exam.domain;

import kr.moondeuk.api.exam.exception.InvalidChoiceException;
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

    static ExamQuestion snapshot(QuizSnapshot src, int order) {
        return new ExamQuestion(src.quizId(), order, src.question(),
                src.choices(), src.answer(), src.sourceRef(), null);
    }

    public static ExamQuestion reconstitute(String quizId, int order, String question,
                                            List<String> choices, String answer, String sourceRef,
                                            String selectedChoice) {
        return new ExamQuestion(quizId, order, question, choices, answer, sourceRef, selectedChoice);
    }

    void select(String selectedChoice) {
        // null 먼저 거른다 — List.of 기반 choices는 contains(null)에서 NPE
        if (selectedChoice == null || !choices.contains(selectedChoice)) {
            throw new InvalidChoiceException(quizId, selectedChoice);
        }
        this.selectedChoice = selectedChoice;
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
