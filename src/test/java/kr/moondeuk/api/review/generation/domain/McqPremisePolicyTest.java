package kr.moondeuk.api.review.generation.domain;

import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class McqPremisePolicyTest {

    @Nested
    class 전제_표현_감지 {

        @Test
        void 다음_중_형태를_감지한다() {
            // when & then
            assertThat(McqPremisePolicy.isPremiseDependent("다음 중 TCP의 특징으로 옳은 것은?")).isTrue();
        }

        @Test
        void 옳지_않은_것_부정형을_감지한다() {
            // when & then
            assertThat(McqPremisePolicy.isPremiseDependent("HTTP 메서드에 대한 설명으로 옳지 않은 것은?")).isTrue();
        }

        @Test
        void 고르시오_지시형을_감지한다() {
            // when & then
            assertThat(McqPremisePolicy.isPremiseDependent("아래에서 정답을 모두 고르시오")).isTrue();
        }

        @Test
        void 공백이_불규칙해도_감지한다() {
            // 질문 내 공백이 여러 칸이거나 줄바꿈이어도 정규화 후 매칭한다.
            assertThat(McqPremisePolicy.isPremiseDependent("다음  중  알맞은  것은?")).isTrue();
        }

        @Test
        void 감지된_표현을_모두_돌려준다() {
            // when
            var phrases = McqPremisePolicy.findPremisePhrases("다음 중 옳은 것은?");

            // then
            assertThat(phrases).contains("다음 중", "옳은 것");
        }
    }

    @Nested
    class 열린_질문은_통과 {

        @Test
        void 단답형_열린_질문은_전제로_보지_않는다() {
            // when & then
            assertThat(McqPremisePolicy.isPremiseDependent(
                    "연결 지향 방식으로 신뢰성 있는 전송을 보장하는 프로토콜은?")).isFalse();
        }

        @Test
        void 개념_정의를_묻는_질문은_통과한다() {
            // when & then
            assertThat(McqPremisePolicy.isPremiseDependent("삼투압을 유발하는 용질의 성질은?")).isFalse();
        }

        @Test
        void null_또는_공백은_통과한다() {
            // when & then
            assertThat(McqPremisePolicy.isPremiseDependent(null)).isFalse();
            assertThat(McqPremisePolicy.isPremiseDependent("   ")).isFalse();
            assertThat(McqPremisePolicy.findPremisePhrases(null)).isEmpty();
        }
    }
}
