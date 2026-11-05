package kr.moondeuk.api.review.generation.queue.repository;

import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;

// 네이티브 쿼리 행 값 변환(DEV-694) — 드라이버가 숫자를 Integer/Long/BigInteger, 시각을 Timestamp/LocalDateTime(UTC) 로 준다.
final class NativeRows {

    static final int ERROR_MESSAGE_MAX = 1000;

    private NativeRows() {
    }

    static String str(Object value) {
        return value == null ? null : value.toString();
    }

    static Integer integer(Object value) {
        return value == null ? null : ((Number) value).intValue();
    }

    static int intOf(Object value) {
        return ((Number) value).intValue();
    }

    static Long longOf(Object value) {
        return value == null ? null : ((Number) value).longValue();
    }

    static Instant instant(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof Timestamp timestamp) {
            return timestamp.toInstant();
        }
        if (value instanceof Instant instant) {
            return instant;
        }
        return ((LocalDateTime) value).toInstant(ZoneOffset.UTC);
    }

    static String truncate(String message) {
        if (message == null) {
            return null;
        }
        return message.length() <= ERROR_MESSAGE_MAX ? message : message.substring(0, ERROR_MESSAGE_MAX);
    }
}
