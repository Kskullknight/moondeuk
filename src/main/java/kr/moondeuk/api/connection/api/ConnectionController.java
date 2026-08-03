package kr.moondeuk.api.connection.api;

import kr.moondeuk.api.connection.api.dto.ConnectionResponse;
import kr.moondeuk.api.connection.api.dto.PageSearchResponse;
import kr.moondeuk.api.connection.application.NotionConnectionService;
import kr.moondeuk.api.connection.application.NotionPageSyncService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@Tag(name = "연동", description = "노션 워크스페이스 연동 목록·수동 동기화·페이지 검색")
@RestController
@RequestMapping("/api/connections")
@RequiredArgsConstructor
public class ConnectionController {

    private final NotionConnectionService connectionService;
    private final NotionPageSyncService syncService;

    @Operation(summary = "연동 목록 조회", description = "로그인 회원이 연동한 노션 워크스페이스 목록을 반환한다.")
    @ApiResponse(responseCode = "200", description = "연동 목록 반환", useReturnTypeSchema = true)
    @GetMapping
    public List<ConnectionResponse> list(@AuthenticationPrincipal Jwt jwt) {
        return connectionService.listConnections(jwt.getSubject()).stream()
                .map(ConnectionResponse::from)
                .toList();
    }

    @Operation(summary = "수동 동기화 시작", description = "지정 연동의 노션 페이지 캐시 재수집을 비동기로 시작한다.")
    @ApiResponses({
            @ApiResponse(responseCode = "202", description = "동기화 접수됨"),
            @ApiResponse(responseCode = "403", description = "본인 소유가 아닌 연동"),
            @ApiResponse(responseCode = "404", description = "연동을 찾을 수 없음"),
            @ApiResponse(responseCode = "409", description = "이미 동기화 진행 중이거나 폐기된 연동")
    })
    @PostMapping("/{connectionId}/sync")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public void sync(@AuthenticationPrincipal Jwt jwt,
                     @Parameter(description = "연동 ID", required = true) @PathVariable String connectionId) {
        syncService.startManualSync(jwt.getSubject(), connectionId);
        syncService.syncAsync(connectionId);
    }

    @Operation(summary = "연동 해제",
            description = "연동을 해제하고 저장된 노션 토큰과 페이지 캐시를 삭제한다. "
                    + "그 연동으로 만든 콘텐츠·퀴즈 폴더는 유지된다. "
                    + "없는 ID와 남의 연동은 모두 404로 위장한다(소유권 노출 방지).")
    @ApiResponses({
            @ApiResponse(responseCode = "204", description = "연동 해제됨"),
            @ApiResponse(responseCode = "404", description = "연동이 없거나 내 연동이 아님")
    })
    @DeleteMapping("/{connectionId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void disconnect(@AuthenticationPrincipal Jwt jwt,
                           @Parameter(description = "연동 ID", required = true) @PathVariable String connectionId) {
        connectionService.disconnect(jwt.getSubject(), connectionId);
    }

    @Operation(summary = "노션 페이지 검색", description = "노션 검색 API로 지정 연동 워크스페이스의 페이지를 실시간 검색한다.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "검색 결과 반환", useReturnTypeSchema = true),
            @ApiResponse(responseCode = "403", description = "본인 소유가 아닌 연동"),
            @ApiResponse(responseCode = "404", description = "연동을 찾을 수 없음"),
            @ApiResponse(responseCode = "502", description = "노션 API 오류")
    })
    @GetMapping("/{connectionId}/pages/search")
    public PageSearchResponse search(@AuthenticationPrincipal Jwt jwt,
                                     @Parameter(description = "연동 ID", required = true) @PathVariable String connectionId,
                                     @Parameter(description = "검색어", required = true) @RequestParam String query) {
        return PageSearchResponse.from(
                connectionService.searchPages(jwt.getSubject(), connectionId, query));
    }
}
