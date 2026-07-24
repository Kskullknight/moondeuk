package kr.moondeuk.api.connection.application;

import kr.moondeuk.api.connection.domain.ConnectionStatus;
import kr.moondeuk.api.connection.domain.NotionConnection;
import kr.moondeuk.api.connection.domain.NotionOauthState;
import kr.moondeuk.api.connection.domain.SyncStatus;
import kr.moondeuk.api.connection.domain.repository.NotionConnectionRepository;
import kr.moondeuk.api.connection.domain.repository.NotionOauthStateRepository;
import kr.moondeuk.api.connection.exception.InvalidOauthStateException;
import kr.moondeuk.api.connection.infrastructure.notion.NotionApiClient;
import kr.moondeuk.api.connection.infrastructure.notion.NotionPageNode;
import kr.moondeuk.api.connection.infrastructure.notion.NotionProperties;
import kr.moondeuk.api.connection.infrastructure.notion.NotionWorkspaceInfo;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class NotionOauthServiceTest {

    InMemoryOauthStateRepository stateRepository;
    InMemoryConnectionRepository connectionRepository;
    StubNotionApiClient notionApiClient;
    NotionOauthService oauthService;

    @BeforeEach
    void setUp() {
        stateRepository = new InMemoryOauthStateRepository();
        connectionRepository = new InMemoryConnectionRepository();
        notionApiClient = new StubNotionApiClient(
                new NotionWorkspaceInfo("token-1", "ws-1", "준수의 워크스페이스", "bot-1"));
        NotionProperties properties = new NotionProperties(
                "client-id", "client-secret", "https://api.moondeuk.kr/api/connections/notion/callback",
                null, null, null, Duration.ofMinutes(10));
        oauthService = new NotionOauthService(
                stateRepository, connectionRepository, notionApiClient, properties);
    }

    @Nested
    class 인가_URL_발급 {

        @Test
        void 노션_인가_URL에_클라이언트와_리다이렉트와_state가_담긴다() {
            // when
            String url = oauthService.buildAuthorizeUrl("member-1");

            // then
            assertThat(url).startsWith("https://api.notion.com/v1/oauth/authorize?");
            assertThat(url).contains("client_id=client-id");
            assertThat(url).contains("response_type=code");
            assertThat(url).contains("owner=user");
            assertThat(url).contains("redirect_uri=");
            String state = url.substring(url.indexOf("state=") + "state=".length());
            assertThat(stateRepository.consume(state)).isPresent();
        }

        @Test
        void 발급_시_만료된_state를_기회적으로_정리한다() {
            // given
            NotionOauthState expired = stateRepository.save(
                    NotionOauthState.issue("member-1", Duration.ofMinutes(-1)));

            // when
            oauthService.buildAuthorizeUrl("member-1");

            // then
            assertThat(stateRepository.consume(expired.getState())).isEmpty();
        }
    }

    @Nested
    class 콜백_처리 {

        @Test
        void 처음_연동하면_새_커넥션이_ACTIVE로_저장된다() {
            // given
            NotionOauthState state = stateRepository.save(
                    NotionOauthState.issue("member-1", Duration.ofMinutes(10)));

            // when
            String connectionId = oauthService.handleCallback("auth-code", state.getState());

            // then
            NotionConnection connection = connectionRepository.findById(connectionId).orElseThrow();
            assertThat(connection.getMemberId()).isEqualTo("member-1");
            assertThat(connection.getWorkspaceId()).isEqualTo("ws-1");
            assertThat(connection.getAccessToken()).isEqualTo("token-1");
            assertThat(connection.getStatus()).isEqualTo(ConnectionStatus.ACTIVE);
            assertThat(connection.getSyncStatus()).isEqualTo(SyncStatus.NEVER_SYNCED);
        }

        @Test
        void 같은_워크스페이스를_재연동하면_기존_커넥션의_토큰이_교체된다() {
            // given
            NotionConnection existing = connectionRepository.save(
                    NotionConnection.connect("member-1", "ws-1", "옛 이름", "bot-0", "old-token"));
            existing.revoke();
            NotionOauthState state = stateRepository.save(
                    NotionOauthState.issue("member-1", Duration.ofMinutes(10)));

            // when
            String connectionId = oauthService.handleCallback("auth-code", state.getState());

            // then - 새 행을 만들지 않고 upsert
            assertThat(connectionId).isEqualTo(existing.getId());
            assertThat(connectionRepository.count()).isEqualTo(1);
            NotionConnection reconnected = connectionRepository.findById(connectionId).orElseThrow();
            assertThat(reconnected.getAccessToken()).isEqualTo("token-1");
            assertThat(reconnected.getWorkspaceName()).isEqualTo("준수의 워크스페이스");
            assertThat(reconnected.getStatus()).isEqualTo(ConnectionStatus.ACTIVE);
        }

        @Test
        void state는_한_번만_쓸_수_있다() {
            // given
            NotionOauthState state = stateRepository.save(
                    NotionOauthState.issue("member-1", Duration.ofMinutes(10)));
            oauthService.handleCallback("auth-code", state.getState());

            // when & then
            assertThatThrownBy(() -> oauthService.handleCallback("auth-code", state.getState()))
                    .isInstanceOf(InvalidOauthStateException.class);
        }

        @Test
        void 모르는_state면_InvalidOauthStateException을_던진다() {
            // when & then
            assertThatThrownBy(() -> oauthService.handleCallback("auth-code", "unknown-state"))
                    .isInstanceOf(InvalidOauthStateException.class);
        }

        @Test
        void 만료된_state면_InvalidOauthStateException을_던진다() {
            // given
            NotionOauthState state = stateRepository.save(
                    NotionOauthState.issue("member-1", Duration.ofMinutes(-1)));

            // when & then
            assertThatThrownBy(() -> oauthService.handleCallback("auth-code", state.getState()))
                    .isInstanceOf(InvalidOauthStateException.class);
        }
    }

    static class InMemoryOauthStateRepository implements NotionOauthStateRepository {

        private final Map<String, NotionOauthState> store = new HashMap<>();

        @Override
        public NotionOauthState save(NotionOauthState state) {
            store.put(state.getState(), state);
            return state;
        }

        @Override
        public Optional<NotionOauthState> consume(String state) {
            return Optional.ofNullable(store.remove(state));
        }

        @Override
        public void deleteAllExpired(Instant now) {
            store.values().removeIf(s -> s.getExpiresAt().isBefore(now));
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

        int count() {
            return store.size();
        }
    }

    static class StubNotionApiClient implements NotionApiClient {

        private final NotionWorkspaceInfo workspaceInfo;

        StubNotionApiClient(NotionWorkspaceInfo workspaceInfo) {
            this.workspaceInfo = workspaceInfo;
        }

        @Override
        public NotionWorkspaceInfo exchangeCode(String code) {
            return workspaceInfo;
        }

        @Override
        public List<NotionPageNode> searchAllPages(String accessToken) {
            return new ArrayList<>();
        }

        @Override
        public List<NotionPageNode> searchPagesByQuery(String accessToken, String query) {
            return new ArrayList<>();
        }

        @Override
        public String fetchPageMarkdown(String accessToken, String notionPageId) {
            return "";
        }
    }
}
