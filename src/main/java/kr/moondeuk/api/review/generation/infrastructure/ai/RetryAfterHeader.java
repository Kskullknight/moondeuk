package kr.moondeuk.api.review.generation.infrastructure.ai;

import java.time.Duration;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;

// HTTP Retry-After 헤더 해석(DEV-610) — OpenAI 429 가 "다시 시도까지 n초"를 알려주면 GenerationRetry 가 그만큼 기다린다.
// 형식은 delay-seconds("20", 드물게 "1.5") 또는 HTTP-date(RFC 1123). 해석할 수 없으면 null — 호출자는 기본 백오프로 돌아간다.
public final class RetryAfterHeader {

    private RetryAfterHeader() {
    }

    public static Duration parse(String value, Instant now) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String text = value.trim();
        try {
            double seconds = Double.parseDouble(text);
            if (Double.isNaN(seconds) || Double.isInfinite(seconds) || seconds < 0) {
                return null;
            }
            return Duration.ofMillis(Math.round(seconds * 1000));
        } catch (NumberFormatException ignored) {
            // HTTP-date 로 이어서 시도
        }
        try {
            Instant at = ZonedDateTime.parse(text, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant();
            Duration untilThen = Duration.between(now, at);
            return untilThen.isNegative() ? Duration.ZERO : untilThen;
        } catch (DateTimeParseException e) {
            return null;
        }
    }
}
