package kr.moondeuk.api.credit.api;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import kr.moondeuk.api.credit.api.dto.AcknowledgeRequest;
import kr.moondeuk.api.credit.api.dto.AnnouncementsResponse;
import kr.moondeuk.api.credit.application.CreditAnnouncementService;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

@Tag(name = "구독·크레딧", description = "크레딧 지급 고지(앱 진입 시 1회 모달)")
@RestController
@RequiredArgsConstructor
public class CreditAnnouncementController {

    private final CreditAnnouncementService announcementService;

    @Operation(summary = "미확인 크레딧 지급 고지 조회",
            description = "display_message가 있고 아직 확인하지 않은 증정 목록과 현재 잔액.")
    @GetMapping("/api/members/me/credits/announcements")
    public AnnouncementsResponse pending(@AuthenticationPrincipal Jwt jwt) {
        return announcementService.pending(jwt.getSubject());
    }

    @Operation(summary = "크레딧 지급 고지 확인",
            description = "CTA 탭 — 전달한 id 중 본인·미확인 건을 확인 처리한다. 멱등.")
    @PostMapping("/api/members/me/credits/announcements/acknowledge")
    public Map<String, Integer> acknowledge(@AuthenticationPrincipal Jwt jwt,
                                            @RequestBody AcknowledgeRequest request) {
        return Map.of("acknowledged",
                announcementService.acknowledge(jwt.getSubject(), request.ids()));
    }
}
