package kr.moondeuk.api.review.generation.domain;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

import kr.moondeuk.api.review.quiz.exception.NoValidQuizException;

class QuizGenerationFailureCodeTest {

    @Test
    void 유효_문항_없음_예외는_AI_ERROR로_축약한다() {
        // NoValidQuizException이 UNKNOWN으로 떨어지면 클라이언트가 사유 없는 실패로 안내한다 (DEV-568).
        assertThat(QuizGenerationFailureCode.from(new NoValidQuizException()))
                .isEqualTo(QuizGenerationFailureCode.AI_ERROR);
    }
}
