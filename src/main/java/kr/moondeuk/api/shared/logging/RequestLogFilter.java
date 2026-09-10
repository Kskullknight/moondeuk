package kr.moondeuk.api.shared.logging;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;

// 모든 요청의 메서드·URI·상태 코드를 traceId 컨텍스트 안에서 단 한 줄로 남긴다.
// /actuator/* (ALB 헬스체크·사이드카 메트릭 스크래핑)는 제외한다 — 운영 로그의 약 80%를 차지하는 노이즈이고,
// 헬스체크 실패는 ALB unhealthy 알람이 잡는다. SentryTracesSampler의 "/api/ 밖은 버린다" 정책과 같은 기준.
public class RequestLogFilter extends OncePerRequestFilter {

    private static final Logger log = LoggerFactory.getLogger(RequestLogFilter.class);
    private static final String ACTUATOR_PREFIX = "/actuator/";

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return request.getRequestURI().startsWith(ACTUATOR_PREFIX);
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException {
        filterChain.doFilter(request, response);
        log.info("{} {} {}", request.getMethod(), request.getRequestURI(), response.getStatus());
    }
}
