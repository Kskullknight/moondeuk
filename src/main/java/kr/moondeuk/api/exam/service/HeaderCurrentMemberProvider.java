package kr.moondeuk.api.exam.service;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.stereotype.Component;
import org.springframework.web.context.annotation.RequestScope;

// 임시. JWT 리소스서버 오면 SecurityContext 읽는 구현으로 교체.
@Component
@RequestScope
public class HeaderCurrentMemberProvider implements CurrentMemberProvider {
    private final HttpServletRequest request;

    public HeaderCurrentMemberProvider(HttpServletRequest request) {
        this.request = request;
    }

    @Override
    public String currentMemberId() {
        String memberId = request.getHeader("X-Member-Id");
        if (memberId == null || memberId.isBlank()) {
            throw new IllegalStateException("X-Member-Id 헤더가 없습니다 (임시 인증)");
        }
        return memberId;
    }
}
