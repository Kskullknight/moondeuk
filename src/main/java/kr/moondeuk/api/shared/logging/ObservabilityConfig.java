package kr.moondeuk.api.shared.logging;

import brave.context.slf4j.MDCScopeDecorator;
import brave.propagation.CurrentTraceContext;
import io.micrometer.tracing.Tracer;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;

@Configuration
public class ObservabilityConfig {

    // ServerHttpObservationFilter(HIGHEST_PRECEDENCE+1) 뒤에 두어야 currentSpan이 존재한다
    @Bean
    public FilterRegistrationBean<TraceIdResponseHeaderFilter> traceIdResponseHeaderFilter(Tracer tracer) {
        FilterRegistrationBean<TraceIdResponseHeaderFilter> registration =
                new FilterRegistrationBean<>(new TraceIdResponseHeaderFilter(tracer));
        registration.setOrder(Ordered.HIGHEST_PRECEDENCE + 2);
        return registration;
    }

    // traceId 컨텍스트 확보 후(TraceIdResponseHeaderFilter 다음) 요청 로그를 남긴다
    @Bean
    public FilterRegistrationBean<RequestLogFilter> requestLogFilter() {
        FilterRegistrationBean<RequestLogFilter> registration =
                new FilterRegistrationBean<>(new RequestLogFilter());
        registration.setOrder(Ordered.HIGHEST_PRECEDENCE + 3);
        return registration;
    }

    @Bean
    public CurrentTraceContext.ScopeDecorator mdcScopeDecorator() {
        return MDCScopeDecorator.get();
    }
}
