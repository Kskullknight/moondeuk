package kr.moondeuk.api.shared.logging;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.MDC;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;

public class MdcMemberIdFilter extends OncePerRequestFilter {

    static final String MDC_KEY = "userId";

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        boolean set = false;
        if (authentication instanceof JwtAuthenticationToken jwtAuthentication) {
            MDC.put(MDC_KEY, jwtAuthentication.getToken().getSubject());
            set = true;
        }
        try {
            filterChain.doFilter(request, response);
        } finally {
            if (set) {
                MDC.remove(MDC_KEY);
            }
        }
    }
}
