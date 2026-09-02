package kr.moondeuk.api.connection.application;

import kr.moondeuk.api.connection.application.dto.ConnectionSummary;
import kr.moondeuk.api.connection.application.dto.NotionPageListing;
import kr.moondeuk.api.connection.domain.NotionConnection;
import kr.moondeuk.api.connection.domain.NotionPage;
import kr.moondeuk.api.connection.repository.NotionConnectionRepository;
import kr.moondeuk.api.connection.repository.NotionPageRepository;
import kr.moondeuk.api.connection.exception.ConnectionAccessDeniedException;
import kr.moondeuk.api.connection.exception.ConnectionNotFoundException;
import kr.moondeuk.api.connection.exception.ConnectionRequiredException;
import kr.moondeuk.api.connection.exception.ConnectionRevokedException;
import kr.moondeuk.api.connection.exception.NotionUnauthorizedException;
import kr.moondeuk.api.connection.infrastructure.notion.NotionApiClient;
import kr.moondeuk.api.connection.infrastructure.notion.NotionPageNode;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Map;

@Service
@RequiredArgsConstructor
public class NotionConnectionService {

    private final NotionConnectionRepository connectionRepository;
    private final NotionPageRepository pageRepository;
    private final NotionApiClient notionApiClient;

    // 페이지 수는 집계 쿼리 1회로 붙인다 — 연동 직후(NEVER_SYNCED·IN_PROGRESS)엔 캐시가 비어 0 이 정상이고,
    // 앱은 syncStatus 로 "확인 중"과 "0개"를 구분한다(QA 2026-09-02).
    public List<ConnectionSummary> listConnections(String memberId) {
        List<NotionConnection> connections = connectionRepository.findAllByMemberId(memberId);
        Map<String, Long> pageCounts = pageRepository.countByConnectionIds(
                connections.stream().map(NotionConnection::getId).toList());
        return connections.stream()
                .map(connection -> new ConnectionSummary(
                        connection, pageCounts.getOrDefault(connection.getId(), 0L)))
                .toList();
    }

    // connectionId가 null이면 단일 연결로 해석한다 (ADR 0011).
    public NotionPageListing getPages(String memberId, String connectionId, int page, int size) {
        NotionConnection connection = connectionId != null
                ? findOwned(memberId, connectionId)
                : findSole(memberId);
        Page<NotionPage> pages = pageRepository.findByConnectionId(connection.getId(), page, size);
        return new NotionPageListing(connection.getSyncStatus(), connection.getLastSyncedAt(), pages);
    }

    // 실시간 프록시. 노션이 401을 주면 연동이 해지된 것이므로 409로 알린다.
    public List<NotionPageNode> searchPages(String memberId, String connectionId, String query) {
        if (query == null || query.isBlank()) {
            throw new IllegalArgumentException("검색어는 비어 있을 수 없습니다.");
        }
        NotionConnection connection = findOwned(memberId, connectionId);
        try {
            return notionApiClient.searchPagesByQuery(connection.getAccessToken(), query);
        } catch (NotionUnauthorizedException e) {
            throw new ConnectionRevokedException();
        }
    }

    private NotionConnection findSole(String memberId) {
        List<NotionConnection> connections = connectionRepository.findAllByMemberId(memberId);
        if (connections.isEmpty()) {
            throw new ConnectionRequiredException();
        }
        if (connections.size() > 1) {
            throw new IllegalArgumentException("연결된 워크스페이스가 여러 개입니다 — connectionId를 지정하세요.");
        }
        return connections.get(0);
    }

    // 연동 해제 — 페이지 캐시와 커넥션 행을 하드 삭제한다. 콘텐츠·퀴즈 폴더는 유지(iOS UX 전제).
    // 소유권 위장: 없는 ID·남의 커넥션 모두 404 (exam 삭제 규칙과 동일).
    @Transactional
    public void disconnect(String memberId, String connectionId) {
        NotionConnection connection = connectionRepository.findById(connectionId)
                .orElseThrow(() -> new ConnectionNotFoundException(connectionId));
        if (!connection.isOwnedBy(memberId)) {
            throw new ConnectionNotFoundException(connectionId);
        }
        pageRepository.deleteAllForConnection(connectionId);
        connectionRepository.delete(connection);
    }

    private NotionConnection findOwned(String memberId, String connectionId) {
        NotionConnection connection = connectionRepository.findById(connectionId)
                .orElseThrow(() -> new ConnectionNotFoundException(connectionId));
        if (!connection.isOwnedBy(memberId)) {
            throw new ConnectionAccessDeniedException();
        }
        return connection;
    }
}
