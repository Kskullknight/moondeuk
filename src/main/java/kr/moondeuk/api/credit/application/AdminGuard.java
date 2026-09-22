package kr.moondeuk.api.credit.application;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class AdminGuard {

    private final AdminProperties adminProperties;

    // subject(=memberId)가 allowlist에 없으면 거부. UI-only 금지 — 서버측 검사.
    public void requireAdmin(String subject) {
        if (!adminProperties.memberIds().contains(subject)) {
            throw new AdminAccessDeniedException(subject);
        }
    }
}
