package kr.moondeuk.api.review.quiz.domain;

public record QuizCommand(String question, String answer) {

    public boolean isValid() {
        return question != null && !question.isBlank()
                && answer != null && !answer.isBlank();
    }
}
