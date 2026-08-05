package kr.moondeuk.api.shared.logging;

import io.sentry.Sentry;
import io.sentry.SentryOptions;
import io.sentry.protocol.Request;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * send-default-pii=true일 때 Sentry로 나가는 요청 컨텍스트에서 민감값을 지운다.
 * 인증 토큰(Authorization 헤더, 쿠키, 바디의 idToken·refreshToken 등)이 외부 SaaS로
 * 유출되지 않도록 prod에서 pii를 켜기 위한 전제. beforeSend는 모든 프로파일에서 돌며
 * 마스킹만 하므로 pii off인 환경에도 무해하다.
 */
@Configuration
public class SentryScrubbingConfig {

    private static final String REDACTED = "[redacted]";

    // 헤더 이름(소문자)이 이 목록이면 값 전체를 가린다.
    private static final Set<String> SENSITIVE_HEADERS = Set.of(
            "authorization", "cookie", "set-cookie", "proxy-authorization", "x-api-key");

    // 키 이름에 이 조각이 들어가면(대소문자 무시) 값을 가린다 (바디/데이터 맵 대상).
    private static final List<String> SENSITIVE_KEY_PARTS = List.of(
            "token", "password", "passwd", "secret", "authorization",
            "credential", "apikey", "api-key", "jwt", "cookie", "session");

    @Bean
    public Sentry.OptionsConfiguration<SentryOptions> sentryScrubber() {
        return options -> options.setBeforeSend((event, hint) -> {
            Request request = event.getRequest();
            if (request != null) {
                scrubHeaders(request);
                request.setCookies(null);
                request.setData(scrub(request.getData()));
            }
            return event;
        });
    }

    private void scrubHeaders(Request request) {
        Map<String, String> headers = request.getHeaders();
        if (headers == null) {
            return;
        }
        headers.replaceAll((name, value) ->
                SENSITIVE_HEADERS.contains(name.toLowerCase()) ? REDACTED : value);
    }

    // 데이터가 Map이면 민감 키를 재귀적으로 가리고, 그 외 타입은 그대로 둔다.
    @SuppressWarnings("unchecked")
    private Object scrub(Object data) {
        if (!(data instanceof Map<?, ?> map)) {
            return data;
        }
        Map<String, Object> result = new java.util.LinkedHashMap<>();
        for (Map.Entry<?, ?> entry : map.entrySet()) {
            String key = String.valueOf(entry.getKey());
            result.put(key, isSensitiveKey(key) ? REDACTED : scrub(entry.getValue()));
        }
        return result;
    }

    private boolean isSensitiveKey(String key) {
        String lower = key.toLowerCase();
        return SENSITIVE_KEY_PARTS.stream().anyMatch(lower::contains);
    }
}
