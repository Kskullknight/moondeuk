package kr.moondeuk.api.review.generation.infrastructure.ai;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;

class RetryAfterHeaderTest {

    private static final Instant NOW = Instant.parse("2026-10-08T12:00:00Z");

    @Test
    void 초_단위_정수는_그_길이의_Duration_이다() {
        assertThat(RetryAfterHeader.parse("20", NOW)).isEqualTo(Duration.ofSeconds(20));
        assertThat(RetryAfterHeader.parse(" 7 ", NOW)).isEqualTo(Duration.ofSeconds(7));
    }

    @Test
    void 소수_초도_받는다() {
        assertThat(RetryAfterHeader.parse("1.5", NOW)).isEqualTo(Duration.ofMillis(1500));
    }

    @Test
    void HTTP_date_는_지금부터_그_시각까지의_길이이고_과거면_0_이다() {
        assertThat(RetryAfterHeader.parse("Thu, 08 Oct 2026 12:00:30 GMT", NOW)).isEqualTo(Duration.ofSeconds(30));
        assertThat(RetryAfterHeader.parse("Thu, 08 Oct 2026 11:59:00 GMT", NOW)).isEqualTo(Duration.ZERO);
    }

    @Test
    void 해석할_수_없거나_음수면_null_이다() {
        assertThat(RetryAfterHeader.parse(null, NOW)).isNull();
        assertThat(RetryAfterHeader.parse("", NOW)).isNull();
        assertThat(RetryAfterHeader.parse("soon", NOW)).isNull();
        assertThat(RetryAfterHeader.parse("-3", NOW)).isNull();
    }
}
