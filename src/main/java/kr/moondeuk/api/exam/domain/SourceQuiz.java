package kr.moondeuk.api.exam.domain;

import java.util.List;

public record SourceQuiz(
        String quizId, String question, List<String> choices, String answer, String sourceRef) {
}
