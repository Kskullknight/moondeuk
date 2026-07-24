package kr.moondeuk.api.review.quiz.domain;

import kr.moondeuk.api.review.quiz.exception.EmptyQuizChoicesException;

import java.util.List;

public record QuizCommand(String question, String answer, List<String> choices) {

    // choices 가 null 이면 조용히 빈 리스트로 만들지 않고 오류로 처리한다(비어 있음은 생성 시점 검증에서 거부).
    public QuizCommand {
        if (choices == null) {
            throw new EmptyQuizChoicesException();
        }
        choices = List.copyOf(choices);
    }

    // 보기 없는 생성 호환용(빈 리스트). 빈 보기는 addQuiz/생성 검증에서 거부된다.
    public QuizCommand(String question, String answer) {
        this(question, answer, List.of());
    }

    public boolean isValid() {
        return question != null && !question.isBlank()
                && answer != null && !answer.isBlank();
    }

    // 객관식 보기 품질 검증: 보기가 2개 이상, 공백 없음, 서로 중복 없음, 정답(answer)이 보기 중 정확히 1개.
    public boolean hasValidChoices() {
        if (choices.size() < 2) {
            return false;
        }
        if (choices.stream().anyMatch(choice -> choice == null || choice.isBlank())) {
            return false;
        }
        if (choices.stream().distinct().count() != choices.size()) {
            return false;
        }
        return choices.stream().filter(choice -> choice.equals(answer)).count() == 1;
    }
}
