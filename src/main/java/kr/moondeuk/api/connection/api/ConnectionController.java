package kr.moondeuk.api.connection.api;

import kr.moondeuk.api.connection.api.dto.ConnectionResponse;
import kr.moondeuk.api.connection.api.dto.PageSearchResponse;
import kr.moondeuk.api.connection.application.NotionConnectionService;
import kr.moondeuk.api.connection.application.NotionPageSyncService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequestMapping("/api/connections")
@RequiredArgsConstructor
public class ConnectionController {

    private final NotionConnectionService connectionService;
    private final NotionPageSyncService syncService;

    @GetMapping
    public List<ConnectionResponse> list(@AuthenticationPrincipal Jwt jwt) {
        return connectionService.listConnections(jwt.getSubject()).stream()
                .map(ConnectionResponse::from)
                .toList();
    }

    @PostMapping("/{connectionId}/sync")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public void sync(@AuthenticationPrincipal Jwt jwt, @PathVariable String connectionId) {
        syncService.startManualSync(jwt.getSubject(), connectionId);
        syncService.syncAsync(connectionId);
    }

    @GetMapping("/{connectionId}/pages/search")
    public PageSearchResponse search(@AuthenticationPrincipal Jwt jwt,
                                     @PathVariable String connectionId,
                                     @RequestParam String query) {
        return PageSearchResponse.from(
                connectionService.searchPages(jwt.getSubject(), connectionId, query));
    }
}
