package kr.moondeuk.api.connection.api;

import kr.moondeuk.api.connection.api.dto.NotionItemListResponse;
import kr.moondeuk.api.connection.application.NotionConnectionService;
import kr.moondeuk.api.shared.auth.LoginMemberId;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

// URL은 content 네임스페이스지만 노션 캐시를 소유한 connection 도메인이 구현한다
@RestController
@RequestMapping("/api/content/sources/notion/items")
@RequiredArgsConstructor
public class NotionItemController implements NotionItemApi {

    private static final int MAX_PAGE_SIZE = 200;

    private final NotionConnectionService connectionService;

    @GetMapping
    public NotionItemListResponse items(@LoginMemberId String memberId,
                                        @RequestParam(required = false) String connectionId,
                                        @RequestParam(defaultValue = "0") int page,
                                        @RequestParam(defaultValue = "100") int size) {
        validatePaging(page, size);
        return NotionItemListResponse.from(connectionService.getPages(memberId, connectionId, page, size));
    }

    private void validatePaging(int page, int size) {
        if (page < 0) {
            throw new IllegalArgumentException("page는 0 이상이어야 합니다.");
        }
        if (size < 1 || size > MAX_PAGE_SIZE) {
            throw new IllegalArgumentException("size는 1 이상 " + MAX_PAGE_SIZE + " 이하여야 합니다.");
        }
    }
}
