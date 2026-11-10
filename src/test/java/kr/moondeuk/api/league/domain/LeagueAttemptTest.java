package kr.moondeuk.api.league.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import kr.moondeuk.api.league.exception.LeagueInvalidElapsedException;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

// 풀이 기록(리그 v2): 한 문항은 리그당 회원마다 한 번. 풀이 시간은 앱이 측정해 보내고 서버는 0 미만 거부·10_000 초과 클램프.
// 제한 시간(문항당 10초)을 넘긴 풀이는 정답 보기를 골랐어도 오답이다.
class LeagueAttemptTest {

    static final Instant NOW = Instant.parse("2026-10-26T01:00:00Z");

    @Nested
    class 기록 {
        @Test
        void 고른_보기_정답_여부_시간_시각을_그대로_담는다() {
            // when
            LeagueAttempt attempt = LeagueAttempt.record("league-1", "member-1", "quiz-1", "서울", true, 4_200L, NOW);

            // then
            assertThat(attempt.getLeagueId()).isEqualTo("league-1");
            assertThat(attempt.getMemberId()).isEqualTo("member-1");
            assertThat(attempt.getQuizId()).isEqualTo("quiz-1");
            assertThat(attempt.getSelectedChoice()).isEqualTo("서울");
            assertThat(attempt.isCorrect()).isTrue();
            assertThat(attempt.getElapsedMs()).isEqualTo(4_200);
            assertThat(attempt.getAnsweredAt()).isEqualTo(NOW);
        }

        @Test
        void 모르겠어요_null_보기도_기록된다() {
            // when
            LeagueAttempt attempt = LeagueAttempt.record("league-1", "member-1", "quiz-1", null, false, 0L, NOW);

            // then
            assertThat(attempt.getSelectedChoice()).isNull();
            assertThat(attempt.isCorrect()).isFalse();
            assertThat(attempt.getElapsedMs()).isZero();
        }
    }

    @Nested
    class 제한_시간 {
        @Test
        void 제한_시간을_넘기면_정답_보기를_골랐어도_오답() {
            // when
            LeagueAttempt attempt = LeagueAttempt.record("l", "m", "q", "서울", true, 10_001L, NOW);

            // then
            assertThat(attempt.isCorrect()).isFalse();
            assertThat(attempt.getElapsedMs()).isEqualTo(LeagueAttempt.LEAGUE_TIME_LIMIT_MS);
        }

        @Test
        void 제한_시간_정확히는_정답_인정() {
            // when
            LeagueAttempt attempt = LeagueAttempt.record("l", "m", "q", "서울", true, 10_000L, NOW);

            // then
            assertThat(attempt.isCorrect()).isTrue();
            assertThat(attempt.getElapsedMs()).isEqualTo(10_000);
        }

        @Test
        void 시간_초과_null_보기는_오답이고_제한_시간으로_기록() {
            // when
            LeagueAttempt attempt = LeagueAttempt.record("l", "m", "q", null, false, 10_000L, NOW);

            // then
            assertThat(attempt.isCorrect()).isFalse();
            assertThat(attempt.getElapsedMs()).isEqualTo(10_000);
        }
    }

    @Nested
    class 풀이_시간 {
        @Test
        void 상한_초과는_10_000_으로_클램프() {
            // when & then
            assertThat(LeagueAttempt.clampElapsed(10_001L)).isEqualTo(LeagueAttempt.LEAGUE_TIME_LIMIT_MS);
            assertThat(LeagueAttempt.clampElapsed(Long.MAX_VALUE)).isEqualTo(10_000);
            assertThat(LeagueAttempt.record("l", "m", "q", "x", false, 999_999L, NOW).getElapsedMs()).isEqualTo(10_000);
        }

        @Test
        void 상한_정확히는_그대로() {
            // when & then
            assertThat(LeagueAttempt.clampElapsed(10_000L)).isEqualTo(10_000);
            assertThat(LeagueAttempt.clampElapsed(9_999L)).isEqualTo(9_999);
        }

        @Test
        void null_과_음수는_예외() {
            // when & then
            assertThatThrownBy(() -> LeagueAttempt.clampElapsed(null)).isInstanceOf(LeagueInvalidElapsedException.class);
            assertThatThrownBy(() -> LeagueAttempt.clampElapsed(-1L)).isInstanceOf(LeagueInvalidElapsedException.class);
            assertThatThrownBy(() -> LeagueAttempt.record("l", "m", "q", "x", false, -5L, NOW))
                    .isInstanceOf(LeagueInvalidElapsedException.class);
        }
    }
}
