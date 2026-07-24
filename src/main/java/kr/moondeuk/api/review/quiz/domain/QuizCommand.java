package kr.moondeuk.api.review.quiz.domain;

import java.util.List;

public record QuizCommand(String question, String answer, List<String> choices) {

    // choices 는 항상 non-null 불변 리스트로 정규화한다(객관식 보기 없으면 빈 리스트).
    public QuizCommand {
        choices = choices == null ? List.of() : List.copyOf(choices);
    }

    // 기존 호출부(보기 없는 생성) 호환용
    public QuizCommand(String question, String answer) {
        this(question, answer, List.of());
    }

    public boolean isValid() {
        return question != null && !question.isBlank()
                && answer != null && !answer.isBlank();
    }
}
