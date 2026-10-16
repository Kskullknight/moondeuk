package kr.moondeuk.api.push.broadcast.api;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import kr.moondeuk.api.credit.application.AdminAccessDeniedException;
import kr.moondeuk.api.credit.application.AdminGuard;
import kr.moondeuk.api.push.broadcast.api.dto.BroadcastPushRequest;
import kr.moondeuk.api.push.broadcast.api.dto.BroadcastPushResponse;
import kr.moondeuk.api.push.broadcast.application.BroadcastCommand;
import kr.moondeuk.api.push.broadcast.application.BroadcastPushService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "관리자 푸시", description = "운영자 브로드캐스트 푸시(내부 전용) — dry-run 지원")
@RestController
@RequiredArgsConstructor
public class AdminBroadcastPushController {

    private final AdminGuard adminGuard;
    private final BroadcastPushService broadcastPushService;

    @Operation(summary = "브로드캐스트 푸시 발송",
            description = "토큰 보유·수신거부 아닌 전 회원에게 발송한다. kind 로 멱등, dryRun=true 면 대상 수만 반환. allowlist 인가.")
    @PostMapping("/api/admin/push/broadcast")
    public BroadcastPushResponse broadcast(@AuthenticationPrincipal Jwt jwt,
                                           @Valid @RequestBody BroadcastPushRequest request) {
        adminGuard.requireAdmin(jwt.getSubject());
        return broadcastPushService.broadcast(new BroadcastCommand(
                request.kind(), request.title(), request.body(), request.deeplinkType(), request.dryRun()));
    }

    @ResponseStatus(HttpStatus.FORBIDDEN)
    @ExceptionHandler(AdminAccessDeniedException.class)
    public void handleForbidden() {
    }
}
