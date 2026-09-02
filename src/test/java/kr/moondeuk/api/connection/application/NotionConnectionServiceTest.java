package kr.moondeuk.api.connection.application;

import kr.moondeuk.api.connection.application.dto.ConnectionSummary;
import kr.moondeuk.api.connection.application.dto.NotionPageListing;
import kr.moondeuk.api.connection.domain.NotionConnection;
import kr.moondeuk.api.connection.domain.NotionPage;
import kr.moondeuk.api.connection.domain.SyncStatus;
import kr.moondeuk.api.connection.repository.NotionConnectionRepository;
import kr.moondeuk.api.connection.repository.NotionPageRepository;
import kr.moondeuk.api.connection.exception.ConnectionAccessDeniedException;
import kr.moondeuk.api.connection.exception.ConnectionNotFoundException;
import kr.moondeuk.api.connection.exception.ConnectionRequiredException;
import kr.moondeuk.api.connection.exception.ConnectionRevokedException;
import kr.moondeuk.api.connection.infrastructure.notion.NotionApiClient;
import kr.moondeuk.api.connection.infrastructure.notion.NotionPageMarkdown;
import kr.moondeuk.api.connection.infrastructure.notion.NotionPageNode;
import kr.moondeuk.api.connection.infrastructure.notion.NotionWorkspaceInfo;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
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
            List<ConnectionSummary> connections = connectionService.listConnections("member-1");

            // then
            assertThat(connections).hasSize(1);
            assertThat(connections.get(0).connection().getWorkspaceId()).isEqualTo("ws-1");
        }

        @Test
        void 캐시된_페이지_수와_동기화_상태를_함께_반환한다() {
            // given — 하나는 동기화 완료(페이지 2), 하나는 연동 직후(캐시 없음)
            NotionConnection synced = activeConnection();
            synced.completeSync();
            pageRepository.replaceAllForConnection(synced.getId(), List.of(
                    NotionPage.of(synced.getId(), "p-1", "하나"),
                    NotionPage.of(synced.getId(), "p-2", "둘")));
            NotionConnection fresh = connectionRepository.save(
                    NotionConnection.connect("member-1", "ws-2", "새 워크스페이스", "bot-2", "token-2"));

            // when
            List<ConnectionSummary> connections = connectionService.listConnections("member-1");

            // then
            ConnectionSummary syncedSummary = connections.stream()
                    .filter(c -> c.connection().getId().equals(synced.getId())).findFirst().orElseThrow();
            ConnectionSummary freshSummary = connections.stream()
                    .filter(c -> c.connection().getId().equals(fresh.getId())).findFirst().orElseThrow();
            assertThat(syncedSummary.pageCount()).isEqualTo(2);
            assertThat(syncedSummary.connection().getSyncStatus()).isEqualTo(SyncStatus.COMPLETED);
            assertThat(freshSummary.pageCount()).isZero();
            assertThat(freshSummary.connection().getSyncStatus()).isEqualTo(SyncStatus.NEVER_SYNCED);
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
        void 계층과_무관하게_모든_페이지를_반환한다() {
            // given - 트리였다면 손자는 걸러졌을 구성. 평탄 목록에서는 전부 나와야 한다
            NotionConnection connection = activeConnection();
            connection.completeSync();
            pageRepository.replaceAllForConnection(connection.getId(), List.of(
                    NotionPage.of(connection.getId(), "root-1", "루트"),
                    NotionPage.of(connection.getId(), "child-1", "자식 표"),
                    NotionPage.of(connection.getId(), "grandchild-1", "손자")));

            // when
            NotionPageListing listing = connectionService.getPages("member-1", connection.getId(), 0, 100);

            // then
            assertThat(listing.syncStatus()).isEqualTo(SyncStatus.COMPLETED);
            assertThat(listing.lastSyncedAt()).isNotNull();
            assertThat(listing.pages().getContent()).extracting(NotionPage::getNotionPageId)
                    .containsExactlyInAnyOrder("root-1", "child-1", "grandchild-1");
        }

        @Test
        void 페이지_크기를_넘으면_다음_페이지로_나뉜다() {
            // given
            NotionConnection connection = activeConnection();
            pageRepository.replaceAllForConnection(connection.getId(), List.of(
                    NotionPage.of(connection.getId(), "page-a", "가 노트"),
                    NotionPage.of(connection.getId(), "page-b", "나 노트"),
                    NotionPage.of(connection.getId(), "page-c", "다 노트")));

            // when
            NotionPageListing first = connectionService.getPages("member-1", connection.getId(), 0, 2);
            NotionPageListing second = connectionService.getPages("member-1", connection.getId(), 1, 2);

            // then - 제목 순 정렬로 페이지 경계가 결정된다
            assertThat(first.pages().getContent()).extracting(NotionPage::getTitle)
                    .containsExactly("가 노트", "나 노트");
            assertThat(first.pages().hasNext()).isTrue();
            assertThat(first.pages().getTotalElements()).isEqualTo(3);
            assertThat(second.pages().getContent()).extracting(NotionPage::getTitle)
                    .containsExactly("다 노트");
            assertThat(second.pages().hasNext()).isFalse();
        }

        @Test
        void 한_번도_수집하지_않았으면_빈_목록이다() {
            // given
            NotionConnection connection = activeConnection();

            // when
            NotionPageListing listing = connectionService.getPages("member-1", connection.getId(), 0, 100);

            // then
            assertThat(listing.syncStatus()).isEqualTo(SyncStatus.NEVER_SYNCED);
            assertThat(listing.pages()).isEmpty();
        }

        @Test
        void 없는_커넥션이면_ConnectionNotFoundException을_던진다() {
            // when & then
            assertThatThrownBy(() -> connectionService.getPages("member-1", "unknown", 0, 100))
                    .isInstanceOf(ConnectionNotFoundException.class);
        }

        @Test
        void 타인의_커넥션이면_ConnectionAccessDeniedException을_던진다() {
            // given
            NotionConnection connection = activeConnection();

            // when & then
            assertThatThrownBy(() -> connectionService.getPages("member-2", connection.getId(), 0, 100))
                    .isInstanceOf(ConnectionAccessDeniedException.class);
        }

        @Test
        void connectionId_없이_조회하면_단일_연결을_사용한다() {
            // given
            NotionConnection connection = activeConnection();
            pageRepository.replaceAllForConnection(connection.getId(), List.of(
                    NotionPage.of(connection.getId(), "root-1", "루트")));

            // when
            NotionPageListing listing = connectionService.getPages("member-1", null, 0, 100);

            // then
            assertThat(listing.pages().getContent()).hasSize(1);
        }

        @Test
        void connectionId_없이_조회할_때_연결이_없으면_ConnectionRequiredException을_던진다() {
            // when & then
            assertThatThrownBy(() -> connectionService.getPages("member-1", null, 0, 100))
                    .isInstanceOf(ConnectionRequiredException.class);
        }

        @Test
        void connectionId_없이_조회할_때_연결이_여러_개면_IllegalArgumentException을_던진다() {
            // given
            activeConnection();
            connectionRepository.save(
                    NotionConnection.connect("member-1", "ws-2", "두 번째", "bot-2", "token-2"));

            // when & then
            assertThatThrownBy(() -> connectionService.getPages("member-1", null, 0, 100))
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
                    new NotionPageNode("found-1", "3주차 정리", null));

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
        void 검색_중_노션이_401이면_ConnectionRevokedException을_던진다() {
            // given
            NotionConnection connection = activeConnection();
            notionApiClient.searchError = true;

            // when & then
            assertThatThrownBy(() -> connectionService.searchPages("member-1", connection.getId(), "검색"))
                    .isInstanceOf(ConnectionRevokedException.class);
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
        public Page<NotionPage> findByConnectionId(String connectionId, int page, int size) {
            // 실제 저장소와 같은 정렬 계약(제목→노션 ID)을 흉내 낸다
            List<NotionPage> sorted = store.getOrDefault(connectionId, List.<NotionPage>of()).stream()
                    .sorted(Comparator.comparing(NotionPage::getTitle)
                            .thenComparing(NotionPage::getNotionPageId))
                    .toList();
            int from = Math.min(page * size, sorted.size());
            int to = Math.min(from + size, sorted.size());
            return new PageImpl<>(sorted.subList(from, to), PageRequest.of(page, size), sorted.size());
        }

        @Override
        public Optional<NotionPage> findByConnectionIdAndNotionPageId(String connectionId, String notionPageId) {
            return store.getOrDefault(connectionId, List.<NotionPage>of()).stream()
                    .filter(p -> p.getNotionPageId().equals(notionPageId))
                    .findFirst();
        }

        @Override
        public void deleteAllForConnection(String connectionId) {
            store.remove(connectionId);
        }

        @Override
        public Map<String, Long> countByConnectionIds(Collection<String> connectionIds) {
            Map<String, Long> counts = new HashMap<>();
            for (String id : connectionIds) {
                if (store.containsKey(id)) {
                    counts.put(id, (long) store.get(id).size());
                }
            }
            return counts;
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
        public NotionPageMarkdown fetchPageMarkdown(String accessToken, String notionPageId) {
            return NotionPageMarkdown.complete("");
        }
    }
}
