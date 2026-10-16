package kr.moondeuk.api.announcement.api;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import kr.moondeuk.api.announcement.api.dto.CreateAnnouncementRequest;
import kr.moondeuk.api.announcement.api.dto.CreateAnnouncementResponse;
import kr.moondeuk.api.announcement.application.AnnouncementService;
import kr.moondeuk.api.credit.application.AdminAccessDeniedException;
import kr.moondeuk.api.credit.application.AdminGuard;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "관리자 공지", description = "운영자 인앱 공지 등록(내부 전용)")
@RestController
@RequiredArgsConstructor
public class AdminAnnouncementController {

    private final AdminGuard adminGuard;
    private final AnnouncementService announcementService;

    @Operation(summary = "인앱 공지 등록",
            description = "audience(ALL|PREMIUM) 대상 공지를 등록한다. allowlist 인가.")
    @PostMapping("/api/admin/announcements")
    public CreateAnnouncementResponse create(@AuthenticationPrincipal Jwt jwt,
                                             @Valid @RequestBody CreateAnnouncementRequest request) {
        adminGuard.requireAdmin(jwt.getSubject());
        long id = announcementService.create(request.audience(), request.title(), request.body());
        return new CreateAnnouncementResponse(id);
    }

    @ResponseStatus(HttpStatus.FORBIDDEN)
    @ExceptionHandler(AdminAccessDeniedException.class)
    public void handleForbidden() {
    }
}
