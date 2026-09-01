package kr.moondeuk.api.connection.api;

import kr.moondeuk.api.connection.api.dto.ConnectionResponse;
import kr.moondeuk.api.connection.api.dto.PageSearchResponse;
import kr.moondeuk.api.connection.application.NotionConnectionService;
import kr.moondeuk.api.connection.application.NotionPageSyncService;
import kr.moondeuk.api.shared.auth.LoginMemberId;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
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
public class ConnectionController implements ConnectionApi{

    private final NotionConnectionService connectionService;
    private final NotionPageSyncService syncService;

    @GetMapping
    public List<ConnectionResponse> list(@LoginMemberId String memberId) {
        return connectionService.listConnections(memberId).stream()
                .map(ConnectionResponse::from)
                .toList();
    }

    @PostMapping("/{connectionId}/sync")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public void sync(@LoginMemberId String memberId,
                     @PathVariable String connectionId) {
        syncService.startManualSync(memberId, connectionId);
    }

    @DeleteMapping("/{connectionId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void disconnect(@LoginMemberId String memberId,
                           @PathVariable String connectionId) {
        connectionService.disconnect(memberId, connectionId);
    }

    @GetMapping("/{connectionId}/pages/search")
    public PageSearchResponse search(@LoginMemberId String memberId,
                                     @PathVariable String connectionId,
                                     @RequestParam String query) {
        return PageSearchResponse.from(
                connectionService.searchPages(memberId, connectionId, query));
    }
}
