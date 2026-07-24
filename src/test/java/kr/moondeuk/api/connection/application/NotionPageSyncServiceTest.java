package kr.moondeuk.api.connection.application;

import kr.moondeuk.api.connection.domain.ConnectionStatus;
import kr.moondeuk.api.connection.domain.NotionConnection;
import kr.moondeuk.api.connection.domain.NotionObjectType;
import kr.moondeuk.api.connection.domain.NotionPage;
import kr.moondeuk.api.connection.domain.SyncStatus;
import kr.moondeuk.api.connection.domain.repository.NotionConnectionRepository;
import kr.moondeuk.api.connection.domain.repository.NotionPageRepository;
import kr.moondeuk.api.connection.exception.ConnectionAccessDeniedException;
import kr.moondeuk.api.connection.exception.ConnectionNotFoundException;
import kr.moondeuk.api.connection.exception.ConnectionRevokedException;
import kr.moondeuk.api.connection.exception.ConnectionSyncInProgressException;
import kr.moondeuk.api.connection.exception.NotionApiException;
import kr.moondeuk.api.connection.exception.NotionUnauthorizedException;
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

class NotionPageSyncServiceTest {

    InMemoryConnectionRepository connectionRepository;
    InMemoryPageRepository pageRepository;
    StubNotionApiClient notionApiClient;
    NotionPageSyncService syncService;

    @BeforeEach
    void setUp() {
        connectionRepository = new InMemoryConnectionRepository();
        pageRepository = new InMemoryPageRepository();
        notionApiClient = new StubNotionApiClient();
        syncService = new NotionPageSyncService(connectionRepository, pageRepository, notionApiClient);
    }

    NotionConnection activeConnection() {
        return connectionRepository.save(
                NotionConnection.connect("member-1", "ws-1", "워크스페이스", "bot-1", "token-1"));
    }

    @Nested
    class 수동_재동기화_시작 {

        @Test
        void 소유한_ACTIVE_커넥션이면_IN_PROGRESS으로_마킹한다() {
            // given
            NotionConnection connection = activeConnection();

            // when
            syncService.startManualSync("member-1", connection.getId());

            // then
            assertThat(connection.getSyncStatus()).isEqualTo(SyncStatus.IN_PROGRESS);
        }

        @Test
        void 없는_커넥션이면_ConnectionNotFoundException을_던진다() {
            // when & then
            assertThatThrownBy(() -> syncService.startManualSync("member-1", "unknown"))
                    .isInstanceOf(ConnectionNotFoundException.class);
        }

        @Test
        void 타인의_커넥션이면_ConnectionAccessDeniedException을_던진다() {
            // given
            NotionConnection connection = activeConnection();

            // when & then
            assertThatThrownBy(() -> syncService.startManualSync("member-2", connection.getId()))
                    .isInstanceOf(ConnectionAccessDeniedException.class);
        }

        @Test
        void REVOKED_커넥션이면_ConnectionRevokedException을_던진다() {
            // given
            NotionConnection connection = activeConnection();
            connection.revoke();

            // when & then
            assertThatThrownBy(() -> syncService.startManualSync("member-1", connection.getId()))
                    .isInstanceOf(ConnectionRevokedException.class);
        }

        @Test
        void 이미_수집_중이면_ConnectionSyncInProgressException을_던진다() {
            // given
            NotionConnection connection = activeConnection();
            syncService.startManualSync("member-1", connection.getId());

            // when & then
            assertThatThrownBy(() -> syncService.startManualSync("member-1", connection.getId()))
                    .isInstanceOf(ConnectionSyncInProgressException.class);
        }
    }

    @Nested
    class 연동_직후_자동_수집_마킹 {

        @Test
        void 수집_중이_아니면_마킹하고_true를_반환한다() {
            // given
            NotionConnection connection = activeConnection();

            // when & then
            assertThat(syncService.tryMarkSyncing(connection.getId())).isTrue();
            assertThat(connection.getSyncStatus()).isEqualTo(SyncStatus.IN_PROGRESS);
        }

        @Test
        void 이미_수집_중이면_false를_반환한다() {
            // given
            NotionConnection connection = activeConnection();
            syncService.tryMarkSyncing(connection.getId());

            // when & then
            assertThat(syncService.tryMarkSyncing(connection.getId())).isFalse();
        }
    }

    @Nested
    class 비동기_수집_실행 {

        @Test
        void 수집_중_커넥션이_삭제되면_페이지를_저장하지_않고_종료한다() {
            // given — 첫 findById는 connection 반환, searchAllPages 성공, 두 번째 findById는 empty
            NotionConnection connection = activeConnection();
            syncService.tryMarkSyncing(connection.getId());
            notionApiClient.pages = List.of(
                    new NotionPageNode("root-1", null, NotionObjectType.PAGE, "공부 노트", null));

            // searchAllPages 호출 후 커넥션이 삭제된 상황을 시뮬레이션
            int[] saveCallCount = {0};
            connectionRepository = new InMemoryConnectionRepository() {
                private int findByIdCallCount = 0;

                @Override
                public Optional<NotionConnection> findById(String connectionId) {
                    findByIdCallCount++;
                    if (findByIdCallCount == 1) {
                        return Optional.of(connection);
                    }
                    return Optional.empty(); // 두 번째 호출 시 커넥션 삭제된 상태
                }

                @Override
                public NotionConnection save(NotionConnection conn) {
                    saveCallCount[0]++;
                    return super.save(conn);
                }
            };
            InMemoryPageRepository spyPageRepository = pageRepository;
            syncService = new NotionPageSyncService(connectionRepository, spyPageRepository, notionApiClient);

            // when
            syncService.syncAsync(connection.getId());

            // then — 페이지 저장 미호출, 커넥션 부활 미호출
            assertThat(spyPageRepository.findAllByConnectionId(connection.getId())).isEmpty();
            assertThat(saveCallCount[0])
                    .as("guard가 save보다 먼저 발동해야 하므로 save 호출 횟수는 0이어야 한다")
                    .isZero();
        }

        @Test
        void 수집에_성공하면_캐시를_전체_교체하고_COMPLETED가_된다() {
            // given
            NotionConnection connection = activeConnection();
            syncService.tryMarkSyncing(connection.getId());
            notionApiClient.pages = List.of(
                    new NotionPageNode("root-1", null, NotionObjectType.PAGE, "공부 노트", null),
                    new NotionPageNode("db-1", "root-1", NotionObjectType.DATABASE, "정리 표", null));

            // when
            syncService.syncAsync(connection.getId());

            // then
            List<NotionPage> cached = pageRepository.findAllByConnectionId(connection.getId());
            assertThat(cached).hasSize(2);
            assertThat(cached).extracting(NotionPage::getNotionPageId)
                    .containsExactlyInAnyOrder("root-1", "db-1");
            assertThat(connection.getSyncStatus()).isEqualTo(SyncStatus.COMPLETED);
            assertThat(connection.getLastSyncedAt()).isNotNull();
        }

        @Test
        void 노션이_401이면_커넥션을_REVOKED로_전환하고_FAILED_처리한다() {
            // given
            NotionConnection connection = activeConnection();
            syncService.tryMarkSyncing(connection.getId());
            notionApiClient.error = new NotionUnauthorizedException();

            // when
            syncService.syncAsync(connection.getId());

            // then
            assertThat(connection.getStatus()).isEqualTo(ConnectionStatus.REVOKED);
            assertThat(connection.getSyncStatus()).isEqualTo(SyncStatus.FAILED);
        }

        @Test
        void 일반_오류면_FAILED_처리하되_커넥션은_ACTIVE로_남는다() {
            // given
            NotionConnection connection = activeConnection();
            syncService.tryMarkSyncing(connection.getId());
            notionApiClient.error = new NotionApiException("노션 서버 오류");

            // when
            syncService.syncAsync(connection.getId());

            // then
            assertThat(connection.getStatus()).isEqualTo(ConnectionStatus.ACTIVE);
            assertThat(connection.getSyncStatus()).isEqualTo(SyncStatus.FAILED);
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
            List<NotionConnection> syncing = store.values().stream()
                    .filter(NotionConnection::isSyncing)
                    .toList();
            syncing.forEach(NotionConnection::failSync);
            return syncing.size();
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
        RuntimeException error;

        @Override
        public NotionWorkspaceInfo exchangeCode(String code) {
            throw new UnsupportedOperationException();
        }

        @Override
        public List<NotionPageNode> searchAllPages(String accessToken) {
            if (error != null) {
                throw error;
            }
            return pages;
        }

        @Override
        public List<NotionPageNode> searchPagesByQuery(String accessToken, String query) {
            return pages;
        }

        @Override
        public String fetchPageMarkdown(String accessToken, String notionPageId) {
            return "";
        }
    }
}
