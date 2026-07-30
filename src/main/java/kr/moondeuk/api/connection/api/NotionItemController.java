package kr.moondeuk.api.connection.api;

import kr.moondeuk.api.connection.api.dto.NotionItemListResponse;
import kr.moondeuk.api.connection.application.NotionConnectionService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "노션 항목", description = "캐시된 노션 페이지 목록을 동기화 상태와 함께 평탄 목록으로 조회")
// URL은 content 네임스페이스지만 노션 캐시를 소유한 connection 도메인이 구현한다
@RestController
@RequestMapping("/api/content/sources/notion/items")
@RequiredArgsConstructor
public class NotionItemController {

    private static final int MAX_PAGE_SIZE = 200;

    private final NotionConnectionService connectionService;

    @Operation(summary = "노션 페이지 목록 조회",
            description = "캐시된 노션 페이지를 {status, items, page, size, totalElements, hasNext} 봉투로 반환한다. "
                    + "계층 없이 제목→노션 ID 순으로 정렬된 평탄 목록이다. connectionId 생략 시 단일 연동을 자동 해석한다.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "동기화 상태와 페이지 목록 반환", useReturnTypeSchema = true),
            @ApiResponse(responseCode = "400", description = "연동 없음/다중 연동 시 connectionId 누락/페이징 파라미터 위반 등"),
            @ApiResponse(responseCode = "403", description = "본인 소유가 아닌 연동"),
            @ApiResponse(responseCode = "404", description = "연동을 찾을 수 없음")
    })
    @GetMapping
    public NotionItemListResponse items(@AuthenticationPrincipal Jwt jwt,
                                        @Parameter(description = "연동 ID(생략 시 단일 연동 자동 해석)") @RequestParam(required = false) String connectionId,
                                        @Parameter(description = "페이지 번호(0부터)") @RequestParam(defaultValue = "0") int page,
                                        @Parameter(description = "페이지 크기(1~200)") @RequestParam(defaultValue = "100") int size) {
        validatePaging(page, size);
        return NotionItemListResponse.from(connectionService.getPages(jwt.getSubject(), connectionId, page, size));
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
