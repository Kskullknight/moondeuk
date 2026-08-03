package kr.moondeuk.api.review.generation.infrastructure.ai;

import kr.moondeuk.api.review.quiz.domain.QuizCommand;

import java.util.List;

public interface LlmClient {
    List<QuizCommand> generateQuizCommands(QuizSourceDocument source, String query);
}
