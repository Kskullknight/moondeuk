package kr.moondeuk.api.connection.application;

import kr.moondeuk.api.connection.domain.NotionConnection;
import kr.moondeuk.api.connection.domain.NotionPage;
import kr.moondeuk.api.connection.domain.SyncStatus;
import kr.moondeuk.api.connection.repository.NotionConnectionRepository;
import kr.moondeuk.api.connection.repository.NotionPageRepository;
import kr.moondeuk.api.connection.exception.NotionApiException;
import kr.moondeuk.api.connection.exception.NotionUnauthorizedException;
import kr.moondeuk.api.connection.infrastructure.notion.NotionApiClient;
import kr.moondeuk.api.connection.infrastructure.notion.NotionPageMarkdown;
import kr.moondeuk.api.connection.infrastructure.notion.NotionPageNode;
import kr.moondeuk.api.connection.infrastructure.notion.NotionWorkspaceInfo;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

// @Async 프록시 없이 동기 호출로 수집 로직만 검증한다
class NotionPageSynchronizerTest {

	InMemoryConnectionRepository connectionRepository;
	InMemoryPageRepository pageRepository;
	StubNotionApiClient notionApiClient;
	NotionPageSynchronizer synchronizer;

	@BeforeEach
	void setUp() {
		connectionRepository = new InMemoryConnectionRepository();
		pageRepository = new InMemoryPageRepository();
		notionApiClient = new StubNotionApiClient();
		synchronizer = new NotionPageSynchronizer(connectionRepository, pageRepository, notionApiClient);
	}

	NotionConnection syncingConnection() {
		NotionConnection connection = connectionRepository.save(
				NotionConnection.connect("member-1", "ws-1", "워크스페이스", "bot-1", "token-1"));
		connectionRepository.markSyncing(connection.getId());
		return connection;
	}

	@Test
	void 수집에_성공하면_캐시를_전체_교체하고_COMPLETED가_된다() {
		// given
		NotionConnection connection = syncingConnection();
		notionApiClient.pages = List.of(
				new NotionPageNode("root-1", "공부 노트", null),
				new NotionPageNode("row-1", "행 페이지", null));

		// when
		synchronizer.syncAsync(connection.getId());

		// then
		List<NotionPage> cached = pageRepository.findAllByConnectionId(connection.getId());
		assertThat(cached).hasSize(2);
		assertThat(cached).extracting(NotionPage::getNotionPageId)
				.containsExactlyInAnyOrder("root-1", "row-1");
		assertThat(connection.getSyncStatus()).isEqualTo(SyncStatus.COMPLETED);
		assertThat(connection.getLastSyncedAt()).isNotNull();
	}

	@Test
	void 노션이_401이면_FAILED_처리한다() {
		// given
		NotionConnection connection = syncingConnection();
		notionApiClient.error = new NotionUnauthorizedException();

		// when
		synchronizer.syncAsync(connection.getId());

		// then
		assertThat(connection.getSyncStatus()).isEqualTo(SyncStatus.FAILED);
	}

	@Test
	void 일반_오류면_FAILED_처리한다() {
		// given
		NotionConnection connection = syncingConnection();
		notionApiClient.error = new NotionApiException("노션 서버 오류");

		// when
		synchronizer.syncAsync(connection.getId());

		// then
		assertThat(connection.getSyncStatus()).isEqualTo(SyncStatus.FAILED);
	}

	@Test
	void 수집_중_커넥션이_삭제되면_페이지를_저장하지_않고_종료한다() {
		// given — 첫 findById는 connection 반환, searchAllPages 성공, 두 번째 findById는 empty
		NotionConnection connection = NotionConnection.connect("member-1", "ws-1", "워크스페이스", "bot-1", "token-1");
		notionApiClient.pages = List.of(
				new NotionPageNode("root-1", "공부 노트", null));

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
		synchronizer = new NotionPageSynchronizer(connectionRepository, pageRepository, notionApiClient);

		// when
		synchronizer.syncAsync(connection.getId());

		// then — 페이지 저장 미호출, 커넥션 부활 미호출
		assertThat(pageRepository.findAllByConnectionId(connection.getId())).isEmpty();
		assertThat(saveCallCount[0])
				.as("guard가 save보다 먼저 발동해야 하므로 save 호출 횟수는 0이어야 한다")
				.isZero();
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

		// 검증용 헬퍼 — 저장 내용을 페이징 없이 그대로 본다
		List<NotionPage> findAllByConnectionId(String connectionId) {
			return store.getOrDefault(connectionId, List.of());
		}

		@Override
		public Page<NotionPage> findByConnectionId(String connectionId, int page, int size) {
			List<NotionPage> all = findAllByConnectionId(connectionId);
			return new PageImpl<>(all, PageRequest.of(page, size), all.size());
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
		public NotionPageMarkdown fetchPageMarkdown(String accessToken, String notionPageId) {
			return NotionPageMarkdown.complete("");
		}
	}
}
