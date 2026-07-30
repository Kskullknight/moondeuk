package kr.moondeuk.api.support;

import kr.moondeuk.api.review.generation.infrastructure.ai.LlmClient;
import kr.moondeuk.api.review.generation.infrastructure.ai.QuizSourceDocument;
import kr.moondeuk.api.review.quiz.domain.QuizCommand;

import java.util.List;

// 실 AWS 호출 없이 미리 지정한 QuizCommand를 반환한다.
// failNext로 1회 실패를, error로 특정 예외의 반복 실패를 시뮬레이션한다.
public class FakeLlmClient implements LlmClient {

    public List<QuizCommand> commands = List.of(new QuizCommand("DDD란?", "도메인 주도 설계",
            List.of("도메인 주도 설계", "데이터 주도 설계", "절차 지향 설계", "관점 지향 설계")));
    public boolean failNext;
    public RuntimeException error;
    public QuizSourceDocument lastSource;

    @Override
    public List<QuizCommand> generateQuizCommands(QuizSourceDocument source, String query) {
        lastSource = source;
        if (error != null) {
            throw error;
        }
        if (failNext) {
            failNext = false;
            throw new RuntimeException("LLM 호출 실패");
        }
        return commands;
    }
}
