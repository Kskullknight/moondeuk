package kr.moondeuk.api.connection.application;

import kr.moondeuk.api.connection.application.dto.NotionPageListing;
import kr.moondeuk.api.connection.domain.NotionConnection;
import kr.moondeuk.api.connection.domain.NotionPage;
import kr.moondeuk.api.connection.domain.repository.NotionConnectionRepository;
import kr.moondeuk.api.connection.domain.repository.NotionPageRepository;
import kr.moondeuk.api.connection.exception.ConnectionAccessDeniedException;
import kr.moondeuk.api.connection.exception.ConnectionNotFoundException;
import kr.moondeuk.api.connection.exception.ConnectionRequiredException;
import kr.moondeuk.api.connection.exception.ConnectionRevokedException;
import kr.moondeuk.api.connection.exception.NotionUnauthorizedException;
import kr.moondeuk.api.connection.infrastructure.notion.NotionApiClient;
import kr.moondeuk.api.connection.infrastructure.notion.NotionPageNode;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class NotionConnectionService {

    private final NotionConnectionRepository connectionRepository;
    private final NotionPageRepository pageRepository;
    private final NotionApiClient notionApiClient;

    public List<NotionConnection> listConnections(String memberId) {
        return connectionRepository.findAllByMemberId(memberId);
    }

    // 캐시 조회는 REVOKED여도 허용한다. connectionId가 null이면 단일 연결로 해석한다 (ADR 0011).
    public NotionPageListing getPages(String memberId, String connectionId) {
        NotionConnection connection = connectionId != null
                ? findOwned(memberId, connectionId)
                : findSole(memberId);
        List<NotionPage> all = pageRepository.findAllByConnectionId(connection.getId());

        Set<String> rootIds = all.stream()
                .filter(NotionPage::isRoot)
                .map(NotionPage::getNotionPageId)
                .collect(Collectors.toSet());
        List<NotionPage> twoLevels = all.stream()
                .filter(page -> page.isRoot() || rootIds.contains(page.getParentId()))
                .toList();

        return new NotionPageListing(connection.getSyncStatus(), connection.getLastSyncedAt(), twoLevels);
    }

    // 실시간 프록시라 ACTIVE 필수. 노션 401을 만나면 그 자리에서 REVOKED로 전환한다.
    // 409를 던지면서도 REVOKED 저장은 커밋되어야 하므로 롤백 대상에서 제외한다.
    @Transactional(noRollbackFor = ConnectionRevokedException.class)
    public List<NotionPageNode> searchPages(String memberId, String connectionId, String query) {
        if (query == null || query.isBlank()) {
            throw new IllegalArgumentException("검색어는 비어 있을 수 없습니다.");
        }
        NotionConnection connection = findOwned(memberId, connectionId);
        if (!connection.isActive()) {
            throw new ConnectionRevokedException();
        }
        try {
            return notionApiClient.searchPagesByQuery(connection.getAccessToken(), query);
        } catch (NotionUnauthorizedException e) {
            connection.revoke();
            connectionRepository.save(connection);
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
