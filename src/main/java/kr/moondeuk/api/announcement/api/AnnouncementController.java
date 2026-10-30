package kr.moondeuk.api.announcement.api;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import kr.moondeuk.api.announcement.api.dto.AcknowledgeAnnouncementsRequest;
import kr.moondeuk.api.announcement.api.dto.AnnouncementResponse;
import kr.moondeuk.api.announcement.application.AnnouncementService;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

@Tag(name = "인앱 공지", description = "범용 인앱 공지(DEV-619) — 앱 진입 시 미확인 공지 노출")
@RestController
@RequiredArgsConstructor
public class AnnouncementController {

    private final AnnouncementService announcementService;

    @Operation(summary = "미확인 공지 조회",
            description = "audience 가 맞고 아직 확인하지 않은 공지 목록. PREMIUM 공지는 구독 활성 회원에게만.")
    @GetMapping("/api/members/me/announcements")
    public List<AnnouncementResponse> pending(@AuthenticationPrincipal Jwt jwt) {
        return announcementService.pending(jwt.getSubject()).stream()
                .map(AnnouncementResponse::from)
                .toList();
    }

    @Operation(summary = "공지 확인",
            description = "전달한 id 를 확인 처리한다. 멱등 — 이미 확인한 id·중복 id 는 무시.")
    @PostMapping("/api/members/me/announcements/acknowledge")
    public Map<String, Integer> acknowledge(@AuthenticationPrincipal Jwt jwt,
                                            @RequestBody AcknowledgeAnnouncementsRequest request) {
        return Map.of("acknowledged",
                announcementService.acknowledge(jwt.getSubject(), request.ids()));
    }
}
