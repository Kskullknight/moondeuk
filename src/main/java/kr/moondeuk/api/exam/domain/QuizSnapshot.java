package kr.moondeuk.api.exam.domain;

import java.util.List;

public record QuizSnapshot
        (String quizId, String question, List<String> choices, String answer, String sourceRef) {
}
