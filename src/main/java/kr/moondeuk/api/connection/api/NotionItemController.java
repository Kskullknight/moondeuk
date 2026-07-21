package kr.moondeuk.api.connection.api;

import kr.moondeuk.api.connection.api.dto.NotionItemListResponse;
import kr.moondeuk.api.connection.application.NotionConnectionService;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

// URL은 content 네임스페이스지만 노션 캐시를 소유한 connection 도메인이 구현한다
@RestController
@RequestMapping("/api/content/sources/notion/items")
@RequiredArgsConstructor
public class NotionItemController {

    private final NotionConnectionService connectionService;

    @GetMapping
    public NotionItemListResponse items(@AuthenticationPrincipal Jwt jwt,
                                        @RequestParam(required = false) String connectionId) {
        return NotionItemListResponse.from(connectionService.getPages(jwt.getSubject(), connectionId));
    }
}
