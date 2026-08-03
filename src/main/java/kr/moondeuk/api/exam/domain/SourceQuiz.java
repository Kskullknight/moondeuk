package kr.moondeuk.api.exam.domain;

import java.util.List;

// 정답은 보기 번호(answerNumber, choices 의 0-based 인덱스)로 전달한다.
public record SourceQuiz(
        String quizId, String question, List<String> choices, int answerNumber, String sourceRef) {
}
