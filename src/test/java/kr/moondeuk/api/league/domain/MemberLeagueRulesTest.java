package kr.moondeuk.api.league.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import kr.moondeuk.api.league.exception.LeagueCreateLimitException;
import kr.moondeuk.api.league.exception.LeagueInvalidPeriodException;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

// 사용자 리그 개설 규칙(리그 v3.1): 시작·종료를 분 단위 시각으로 받는다(초·밀리초 버림).
// 예약 시작 now < startsAt ≤ now+30일, 기간 1시간~14일. 바로 시작 now+1시간 ≤ endsAt ≤ now+14일. 동시 PREPARING·UPCOMING·RUNNING 3개.
class MemberLeagueRulesTest {

    static final MemberLeagueRules RULES = new MemberLeagueRules(30, 14, 60, 3);
    static final Instant NOW = Instant.parse("2026-10-27T03:00:00Z");
    static final Duration HOUR = Duration.ofHours(1);
    static final Duration DAYS_14 = Duration.ofDays(14);
    static final Duration DAYS_30 = Duration.ofDays(30);
    static final Instant STARTS_AT = NOW.plus(Duration.ofDays(1));

    @Nested
    class 예약_시작 {
        @Test
        void 시작은_지금보다_뒤여야_한다() {
            // when & then
            assertThatThrownBy(() -> RULES.validatePeriod(false, NOW, NOW.plus(HOUR.multipliedBy(2)), NOW))
                    .isInstanceOf(LeagueInvalidPeriodException.class);
            assertThatCode(() -> RULES.validatePeriod(false, NOW.plusSeconds(60), NOW.plusSeconds(60).plus(HOUR), NOW))
                    .doesNotThrowAnyException();
        }

        @Test
        void 시작은_지금_더하기_30일까지다() {
            // given
            Instant last = NOW.plus(DAYS_30);

            // when & then
            assertThatCode(() -> RULES.validatePeriod(false, last, last.plus(HOUR), NOW)).doesNotThrowAnyException();
            assertThatThrownBy(() -> RULES.validatePeriod(false, last.plusSeconds(60), last.plusSeconds(60).plus(HOUR), NOW))
                    .isInstanceOf(LeagueInvalidPeriodException.class);
        }

        @Test
        void 기간은_정확히_1시간부터_정확히_14일까지다() {
            // when & then
            assertThatCode(() -> RULES.validatePeriod(false, STARTS_AT, STARTS_AT.plus(HOUR), NOW)).doesNotThrowAnyException();
            assertThatThrownBy(() -> RULES.validatePeriod(false, STARTS_AT, STARTS_AT.plus(HOUR).minusSeconds(60), NOW))
                    .isInstanceOf(LeagueInvalidPeriodException.class);
            assertThatCode(() -> RULES.validatePeriod(false, STARTS_AT, STARTS_AT.plus(DAYS_14), NOW)).doesNotThrowAnyException();
            assertThatThrownBy(() -> RULES.validatePeriod(false, STARTS_AT, STARTS_AT.plus(DAYS_14).plusSeconds(60), NOW))
                    .isInstanceOf(LeagueInvalidPeriodException.class);
            assertThatThrownBy(() -> RULES.validatePeriod(false, STARTS_AT, STARTS_AT.minus(HOUR), NOW))
                    .isInstanceOf(LeagueInvalidPeriodException.class);
        }

        @Test
        void 시각은_분_단위로_버린_값을_돌려준다() {
            // given
            Instant start = Instant.parse("2026-10-28T12:30:59.999Z");
            Instant end = Instant.parse("2026-10-28T15:00:01Z");

            // when
            MemberLeagueRules.Period period = RULES.validatePeriod(false, start, end, NOW);

            // then
            assertThat(period.startsAt()).isEqualTo(Instant.parse("2026-10-28T12:30:00Z"));
            assertThat(period.endsAt()).isEqualTo(Instant.parse("2026-10-28T15:00:00Z"));
        }

        @Test
        void 버린_뒤의_값으로_검사한다() {
            // given — 지금 12:00:30, 시작 12:00:59 → 12:00 으로 버려져 지금보다 앞
            Instant now = Instant.parse("2026-10-27T12:00:30Z");
            Instant start = Instant.parse("2026-10-27T12:00:59Z");
            // 시작 13:00:00, 종료 13:59:59 → 13:59 로 버려져 1시간 미만
            Instant start2 = Instant.parse("2026-10-27T13:00:00Z");
            Instant end2 = Instant.parse("2026-10-27T13:59:59Z");

            // when & then
            assertThatThrownBy(() -> RULES.validatePeriod(false, start, start.plus(HOUR.multipliedBy(2)), now))
                    .isInstanceOf(LeagueInvalidPeriodException.class);
            assertThatThrownBy(() -> RULES.validatePeriod(false, start2, end2, now))
                    .isInstanceOf(LeagueInvalidPeriodException.class);
        }

        @Test
        void 시각이_없으면_예외() {
            // when & then
            assertThatThrownBy(() -> RULES.validatePeriod(false, null, STARTS_AT.plus(HOUR), NOW))
                    .isInstanceOf(LeagueInvalidPeriodException.class);
            assertThatThrownBy(() -> RULES.validatePeriod(false, STARTS_AT, null, NOW))
                    .isInstanceOf(LeagueInvalidPeriodException.class);
        }
    }

    @Nested
    class 바로_시작 {
        @Test
        void 종료는_지금_더하기_1시간부터_14일까지다() {
            // when & then — now 는 분 경계(03:00:00)
            assertThatCode(() -> RULES.validatePeriod(true, null, NOW.plus(HOUR), NOW)).doesNotThrowAnyException();
            assertThatThrownBy(() -> RULES.validatePeriod(true, null, NOW.plus(HOUR).minusSeconds(60), NOW))
                    .isInstanceOf(LeagueInvalidPeriodException.class);
            assertThatCode(() -> RULES.validatePeriod(true, null, NOW.plus(DAYS_14), NOW)).doesNotThrowAnyException();
            assertThatThrownBy(() -> RULES.validatePeriod(true, null, NOW.plus(DAYS_14).plusSeconds(60), NOW))
                    .isInstanceOf(LeagueInvalidPeriodException.class);
        }

        @Test
        void 시작_시각은_무시하고_null_로_돌려준다() {
            // given — 과거 시작 시각이 와도 바로 시작이면 검사하지 않는다
            Instant ignored = NOW.minus(Duration.ofDays(3));

            // when
            MemberLeagueRules.Period period = RULES.validatePeriod(true, ignored, NOW.plus(Duration.ofDays(2)).plusSeconds(42), NOW);

            // then
            assertThat(period.startsAt()).isNull();
            assertThat(period.endsAt()).isEqualTo(NOW.plus(Duration.ofDays(2)));
        }

        @Test
        void 버린_종료가_지금_더하기_1시간보다_앞이면_예외() {
            // given — 지금 03:00:30, 종료 04:00:59 → 04:00 은 지금+1시간(04:00:30)보다 앞
            Instant now = NOW.plusSeconds(30);

            // when & then
            assertThatThrownBy(() -> RULES.validatePeriod(true, null, NOW.plus(HOUR).plusSeconds(59), now))
                    .isInstanceOf(LeagueInvalidPeriodException.class);
        }

        @Test
        void 종료가_없으면_예외() {
            // when & then
            assertThatThrownBy(() -> RULES.validatePeriod(true, null, null, NOW))
                    .isInstanceOf(LeagueInvalidPeriodException.class);
        }
    }

    @Nested
    class 동시_개설 {
        League preparing() {
            return League.createByMember("l", "리그", "c", LeagueJoinMode.PUBLIC, null, false, STARTS_AT,
                    STARTS_AT.plus(Duration.ofDays(2)), "j", NOW);
        }

        @Test
        void 활성_리그가_2개면_통과하고_3개면_LEAGUE_CREATE_LIMIT() {
            // given
            List<League> two = List.of(preparing(), preparing());
            List<League> three = List.of(preparing(), preparing(), preparing());

            // when & then
            assertThatCode(() -> RULES.checkActiveLimit(two, NOW)).doesNotThrowAnyException();
            assertThatThrownBy(() -> RULES.checkActiveLimit(three, NOW))
                    .isInstanceOf(LeagueCreateLimitException.class)
                    .satisfies(e -> assertThat(((LeagueCreateLimitException) e).getLimit()).isEqualTo(3));
        }

        @Test
        void 취소된_리그는_세지_않는다() {
            // given
            League canceled = preparing();
            canceled.failPreparation();

            // when & then
            assertThatCode(() -> RULES.checkActiveLimit(List.of(preparing(), preparing(), canceled), NOW))
                    .doesNotThrowAnyException();
        }
    }
}
