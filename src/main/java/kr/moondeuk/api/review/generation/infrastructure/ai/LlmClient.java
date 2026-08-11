package kr.moondeuk.api.review.generation.infrastructure.ai;

import kr.moondeuk.api.review.quiz.domain.QuizCommand;

import java.util.List;

public interface LlmClient {
    List<QuizCommand> generateQuizCommands(QuizSourceDocument source, String query);

    // DEV-415 적층 실험용 — 지정 모델로 평문 요약 1회. 응답 텍스트를 그대로 반환한다.
    String summarize(String modelId, String systemPrompt, String userPrompt);

    // DEV-415 적층 실험용 — 메모리 상 마크다운에서 v4와 동일 프롬프트·스키마로 생성 (생성 모델은 프로덕션 고정).
    List<QuizCommand> generateQuizCommandsFromMarkdown(String markdown);
}
