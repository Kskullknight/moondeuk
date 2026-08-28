package kr.moondeuk.api.shared.logging;

import io.sentry.CustomSamplingContext;
import io.sentry.SamplingContext;
import io.sentry.SentryOptions;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.stereotype.Component;

/**
 * Sentry 트랜잭션(성능 추적) 샘플링 — 우리 API(/api/**)만 기록한다.
 * <p>
 * prod 트랜잭션의 80%가 Prometheus 스크래핑(/actuator/prometheus)이고 나머지 상당수가 봇 스캔(/.env.bak 등)이라
 * 쿼터를 낭비하고 Failure Rate를 오염시켰다. 봇 경로는 무한히 새로 생기므로 블랙리스트 대신
 * 화이트리스트(모든 컨트롤러는 /api/ 아래)로 거른다. 샘플러는 요청 시작 시점에 결정하므로
 * 버려지는 요청은 span 수집 비용조차 들지 않는다.
 * <p>
 * 반환값: null = sentry.traces-sample-rate(환경별 설정)에 맡김, 0.0 = 절대 기록하지 않음.
 * 요청 컨텍스트가 없는 트랜잭션(수동 시작)은 정책 대상이 아니므로 기본값에 맡긴다.
 */
@Component
public class SentryTracesSampler implements SentryOptions.TracesSamplerCallback {

    static final String API_PREFIX = "/api/";

    @Override
    public Double sample(SamplingContext context) {
        HttpServletRequest request = servletRequest(context);
        if (request == null) {
            return null;
        }
        return request.getRequestURI().startsWith(API_PREFIX) ? null : 0.0;
    }

    // SentryTracingFilter가 커스텀 컨텍스트 "request" 키에 서블릿 요청을 넣어준다.
    private static HttpServletRequest servletRequest(SamplingContext context) {
        CustomSamplingContext custom = context.getCustomSamplingContext();
        if (custom == null) {
            return null;
        }
        return custom.get("request") instanceof HttpServletRequest request ? request : null;
    }
}
