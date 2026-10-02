package kr.moondeuk.api.review.generation.domain;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

import kr.moondeuk.api.review.generation.exception.OpenAiApiException;
import kr.moondeuk.api.review.quiz.exception.NoValidQuizException;

class QuizGenerationFailureCodeTest {

    @Test
    void 유효_문항_없음_예외는_AI_ERROR로_축약한다() {
        // NoValidQuizException이 UNKNOWN으로 떨어지면 클라이언트가 사유 없는 실패로 안내한다 (DEV-568).
        assertThat(QuizGenerationFailureCode.from(new NoValidQuizException()))
                .isEqualTo(QuizGenerationFailureCode.AI_ERROR);
    }

    @Test
    void OpenAI_API_예외는_AI_ERROR로_축약한다() {
        // 운영 생성 경로가 OpenAI 를 쓰면(DEV-590) 429·5xx 소진이 UNKNOWN 으로 떨어져 클라이언트 안내가 사유 없음이 된다
        assertThat(QuizGenerationFailureCode.from(new OpenAiApiException("rate_limit_exceeded", 429, null)))
                .isEqualTo(QuizGenerationFailureCode.AI_ERROR);
        assertThat(QuizGenerationFailureCode.from(new OpenAiApiException(new RuntimeException("refused"))))
                .isEqualTo(QuizGenerationFailureCode.AI_ERROR);
    }
}
