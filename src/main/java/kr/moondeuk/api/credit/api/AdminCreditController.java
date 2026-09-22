package kr.moondeuk.api.credit.api;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import kr.moondeuk.api.credit.api.dto.AdminGrantRequest;
import kr.moondeuk.api.credit.api.dto.AdminGrantResponse;
import kr.moondeuk.api.credit.api.dto.AdminReverseRequest;
import kr.moondeuk.api.credit.application.AdminAccessDeniedException;
import kr.moondeuk.api.credit.application.AdminCreditService;
import kr.moondeuk.api.credit.application.AdminGrantCommand;
import kr.moondeuk.api.credit.application.AdminGuard;
import kr.moondeuk.api.credit.application.InvalidAdminGrantException;
import kr.moondeuk.api.credit.application.MemberNotFoundException;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "관리자 크레딧", description = "운영자 수동 크레딧 증정(내부 전용)")
@RestController
@RequiredArgsConstructor
public class AdminCreditController {

    private final AdminGuard adminGuard;
    private final AdminCreditService adminCreditService;

    @Operation(summary = "관리자 크레딧 증정",
            description = "대상 회원에게 크레딧을 수동 증정한다. refId(UUID)로 멱등. allowlist 인가.")
    @PostMapping("/api/admin/credits/grant")
    public AdminGrantResponse grant(@AuthenticationPrincipal Jwt jwt,
                                    @RequestBody AdminGrantRequest request) {
        adminGuard.requireAdmin(jwt.getSubject());
        AdminGrantCommand command = new AdminGrantCommand(
                request.memberId(), request.amount(), request.reasonCode(), request.memo(),
                request.refId(), request.displayMessage(), jwt.getSubject());
        return AdminGrantResponse.from(adminCreditService.grant(command));
    }

    @Operation(summary = "관리자 크레딧 회수(정정)",
            description = "잘못 준 증정을 음수 ADMIN_GRANT로 역분개한다. refId는 원본과 다른 새 UUID.")
    @PostMapping("/api/admin/credits/reverse")
    public AdminGrantResponse reverse(@AuthenticationPrincipal Jwt jwt,
                                      @RequestBody AdminReverseRequest request) {
        adminGuard.requireAdmin(jwt.getSubject());
        return AdminGrantResponse.from(adminCreditService.reverse(
                request.memberId(), request.amount(), request.refId(), request.memo(), jwt.getSubject()));
    }

    @ResponseStatus(HttpStatus.FORBIDDEN)
    @ExceptionHandler(AdminAccessDeniedException.class)
    public void handleForbidden() {
    }

    @ResponseStatus(HttpStatus.BAD_REQUEST)
    @ExceptionHandler(InvalidAdminGrantException.class)
    public void handleBadRequest() {
    }

    @ResponseStatus(HttpStatus.NOT_FOUND)
    @ExceptionHandler(MemberNotFoundException.class)
    public void handleNotFound() {
    }
}
