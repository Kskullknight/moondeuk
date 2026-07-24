package kr.moondeuk.api.connection.application;

import kr.moondeuk.api.connection.application.dto.NotionPageListing;
import kr.moondeuk.api.connection.domain.ConnectionStatus;
import kr.moondeuk.api.connection.domain.NotionConnection;
import kr.moondeuk.api.connection.domain.NotionObjectType;
import kr.moondeuk.api.connection.domain.NotionPage;
import kr.moondeuk.api.connection.domain.SyncStatus;
import kr.moondeuk.api.connection.domain.repository.NotionConnectionRepository;
import kr.moondeuk.api.connection.domain.repository.NotionPageRepository;
import kr.moondeuk.api.connection.exception.ConnectionAccessDeniedException;
import kr.moondeuk.api.connection.exception.ConnectionNotFoundException;
import kr.moondeuk.api.connection.exception.ConnectionRequiredException;
import kr.moondeuk.api.connection.exception.ConnectionRevokedException;
import kr.moondeuk.api.connection.infrastructure.notion.NotionApiClient;
import kr.moondeuk.api.connection.infrastructure.notion.NotionPageNode;
import kr.moondeuk.api.connection.infrastructure.notion.NotionWorkspaceInfo;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class NotionConnectionServiceTest {

    InMemoryConnectionRepository connectionRepository;
    InMemoryPageRepository pageRepository;
    StubNotionApiClient notionApiClient;
    NotionConnectionService connectionService;

    @BeforeEach
    void setUp() {
        connectionRepository = new InMemoryConnectionRepository();
        pageRepository = new InMemoryPageRepository();
        notionApiClient = new StubNotionApiClient();
        connectionService = new NotionConnectionService(
                connectionRepository, pageRepository, notionApiClient);
    }

    NotionConnection activeConnection() {
        return connectionRepository.save(
                NotionConnection.connect("member-1", "ws-1", "워크스페이스", "bot-1", "token-1"));
    }

    @Nested
    class 연동_목록 {

        @Test
        void 회원의_커넥션만_반환한다() {
            // given
            activeConnection();
            connectionRepository.save(
                    NotionConnection.connect("member-2", "ws-9", "남의 것", "bot-9", "token-9"));

            // when
            List<NotionConnection> connections = connectionService.listConnections("member-1");

            // then
            assertThat(connections).hasSize(1);
            assertThat(connections.get(0).getWorkspaceId()).isEqualTo("ws-1");
        }

        @Test
        void 연동이_없으면_빈_목록이다() {
            // when & then
            assertThat(connectionService.listConnections("member-1")).isEmpty();
        }
    }

    @Nested
    class 페이지_목록_조회 {

        @Test
        void 루트와_직계_자식까지_2계층만_반환한다() {
            // given
            NotionConnection connection = activeConnection();
            connection.completeSync();
            pageRepository.replaceAllForConnection(connection.getId(), List.of(
                    NotionPage.of(connection.getId(), "root-1", null, NotionObjectType.PAGE, "루트"),
                    NotionPage.of(connection.getId(), "child-1", "root-1", NotionObjectType.DATABASE, "자식 표"),
                    NotionPage.of(connection.getId(), "grandchild-1", "child-1", NotionObjectType.PAGE, "손자")));

            // when
            NotionPageListing listing = connectionService.getPages("member-1", connection.getId());

            // then
            assertThat(listing.syncStatus()).isEqualTo(SyncStatus.COMPLETED);
            assertThat(listing.lastSyncedAt()).isNotNull();
            assertThat(listing.pages()).extracting(NotionPage::getNotionPageId)
                    .containsExactlyInAnyOrder("root-1", "child-1");
        }

        @Test
        void REVOKED_커넥션이어도_캐시는_조회할_수_있다() {
            // given
            NotionConnection connection = activeConnection();
            connection.revoke();
            pageRepository.replaceAllForConnection(connection.getId(), List.of(
                    NotionPage.of(connection.getId(), "root-1", null, NotionObjectType.PAGE, "루트")));

            // when
            NotionPageListing listing = connectionService.getPages("member-1", connection.getId());

            // then
            assertThat(listing.pages()).hasSize(1);
        }

        @Test
        void 한_번도_수집하지_않았으면_빈_목록이다() {
            // given
            NotionConnection connection = activeConnection();

            // when
            NotionPageListing listing = connectionService.getPages("member-1", connection.getId());

            // then
            assertThat(listing.syncStatus()).isEqualTo(SyncStatus.NEVER_SYNCED);
            assertThat(listing.pages()).isEmpty();
        }

        @Test
        void 없는_커넥션이면_ConnectionNotFoundException을_던진다() {
            // when & then
            assertThatThrownBy(() -> connectionService.getPages("member-1", "unknown"))
                    .isInstanceOf(ConnectionNotFoundException.class);
        }

        @Test
        void 타인의_커넥션이면_ConnectionAccessDeniedException을_던진다() {
            // given
            NotionConnection connection = activeConnection();

            // when & then
            assertThatThrownBy(() -> connectionService.getPages("member-2", connection.getId()))
                    .isInstanceOf(ConnectionAccessDeniedException.class);
        }

        @Test
        void connectionId_없이_조회하면_단일_연결을_사용한다() {
            // given
            NotionConnection connection = activeConnection();
            pageRepository.replaceAllForConnection(connection.getId(), List.of(
                    NotionPage.of(connection.getId(), "root-1", null, NotionObjectType.PAGE, "루트")));

            // when
            NotionPageListing listing = connectionService.getPages("member-1", null);

            // then
            assertThat(listing.pages()).hasSize(1);
        }

        @Test
        void connectionId_없이_조회할_때_연결이_없으면_ConnectionRequiredException을_던진다() {
            // when & then
            assertThatThrownBy(() -> connectionService.getPages("member-1", null))
                    .isInstanceOf(ConnectionRequiredException.class);
        }

        @Test
        void connectionId_없이_조회할_때_연결이_여러_개면_IllegalArgumentException을_던진다() {
            // given
            activeConnection();
            connectionRepository.save(
                    NotionConnection.connect("member-1", "ws-2", "두 번째", "bot-2", "token-2"));

            // when & then
            assertThatThrownBy(() -> connectionService.getPages("member-1", null))
                    .isInstanceOf(IllegalArgumentException.class);
        }
    }

    @Nested
    class 실시간_검색_프록시 {

        @Test
        void 커넥션_토큰으로_노션을_실시간_검색한다() {
            // given
            NotionConnection connection = activeConnection();
            notionApiClient.pages = List.of(
                    new NotionPageNode("found-1", "root-1", NotionObjectType.PAGE, "3주차 정리", null));

            // when
            List<NotionPageNode> results =
                    connectionService.searchPages("member-1", connection.getId(), "3주차");

            // then
            assertThat(results).hasSize(1);
            assertThat(notionApiClient.lastSearchToken).isEqualTo("token-1");
            assertThat(notionApiClient.lastSearchQuery).isEqualTo("3주차");
        }

        @Test
        void 빈_검색어면_IllegalArgumentException을_던진다() {
            // given
            NotionConnection connection = activeConnection();

            // when & then
            assertThatThrownBy(() -> connectionService.searchPages("member-1", connection.getId(), " "))
                    .isInstanceOf(IllegalArgumentException.class);
        }

        @Test
        void REVOKED_커넥션이면_ConnectionRevokedException을_던진다() {
            // given
            NotionConnection connection = activeConnection();
            connection.revoke();

            // when & then
            assertThatThrownBy(() -> connectionService.searchPages("member-1", connection.getId(), "검색"))
                    .isInstanceOf(ConnectionRevokedException.class);
        }

        @Test
        void 검색_중_노션이_401이면_커넥션을_REVOKED로_바꾸고_ConnectionRevokedException을_던진다() {
            // given
            NotionConnection connection = activeConnection();
            notionApiClient.searchError = true;

            // when & then
            assertThatThrownBy(() -> connectionService.searchPages("member-1", connection.getId(), "검색"))
                    .isInstanceOf(ConnectionRevokedException.class);
            assertThat(connection.getStatus()).isEqualTo(ConnectionStatus.REVOKED);
        }
    }

    static class InMemoryConnectionRepository implements NotionConnectionRepository {

        private final Map<String, NotionConnection> store = new HashMap<>();

        @Override
        public NotionConnection save(NotionConnection connection) {
            store.put(connection.getId(), connection);
            return connection;
        }

        @Override
        public Optional<NotionConnection> findById(String connectionId) {
            return Optional.ofNullable(store.get(connectionId));
        }

        @Override
        public Optional<NotionConnection> findByMemberIdAndWorkspaceId(String memberId, String workspaceId) {
            return store.values().stream()
                    .filter(c -> c.getMemberId().equals(memberId) && c.getWorkspaceId().equals(workspaceId))
                    .findFirst();
        }

        @Override
        public List<NotionConnection> findAllByMemberId(String memberId) {
            return store.values().stream()
                    .filter(c -> c.getMemberId().equals(memberId))
                    .toList();
        }

        @Override
        public int markSyncing(String connectionId) {
            NotionConnection connection = store.get(connectionId);
            if (connection == null || connection.isSyncing()) {
                return 0;
            }
            connection.startSync();
            return 1;
        }

        @Override
        public int markAllSyncingAsFailed() {
            return 0;
        }

        @Override
        public void delete(NotionConnection connection) {
            store.remove(connection.getId());
        }
    }

    static class InMemoryPageRepository implements NotionPageRepository {

        private final Map<String, List<NotionPage>> store = new HashMap<>();

        @Override
        public void replaceAllForConnection(String connectionId, List<NotionPage> pages) {
            store.put(connectionId, new ArrayList<>(pages));
        }

        @Override
        public List<NotionPage> findAllByConnectionId(String connectionId) {
            return store.getOrDefault(connectionId, List.of());
        }

        @Override
        public Optional<NotionPage> findByConnectionIdAndNotionPageId(String connectionId, String notionPageId) {
            return findAllByConnectionId(connectionId).stream()
                    .filter(p -> p.getNotionPageId().equals(notionPageId))
                    .findFirst();
        }

        @Override
        public void deleteAllForConnection(String connectionId) {
            store.remove(connectionId);
        }
    }

    static class StubNotionApiClient implements NotionApiClient {

        List<NotionPageNode> pages = List.of();
        boolean searchError;
        String lastSearchToken;
        String lastSearchQuery;

        @Override
        public NotionWorkspaceInfo exchangeCode(String code) {
            throw new UnsupportedOperationException();
        }

        @Override
        public List<NotionPageNode> searchAllPages(String accessToken) {
            return pages;
        }

        @Override
        public List<NotionPageNode> searchPagesByQuery(String accessToken, String query) {
            lastSearchToken = accessToken;
            lastSearchQuery = query;
            if (searchError) {
                throw new kr.moondeuk.api.connection.exception.NotionUnauthorizedException();
            }
            return pages;
        }

        @Override
        public String fetchPageMarkdown(String accessToken, String notionPageId) {
            return "";
        }
    }
}
