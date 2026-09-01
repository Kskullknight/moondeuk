package kr.moondeuk.api.connection.application;

import kr.moondeuk.api.connection.domain.NotionConnection;
import kr.moondeuk.api.connection.domain.SyncStatus;
import kr.moondeuk.api.connection.repository.NotionConnectionRepository;
import kr.moondeuk.api.connection.exception.ConnectionAccessDeniedException;
import kr.moondeuk.api.connection.exception.ConnectionNotFoundException;
import kr.moondeuk.api.connection.exception.ConnectionSyncInProgressException;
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
	RecordingSynchronizer synchronizer;
	NotionPageSyncService syncService;

	@BeforeEach
	void setUp() {
		connectionRepository = new InMemoryConnectionRepository();
		synchronizer = new RecordingSynchronizer();
		syncService = new NotionPageSyncService(connectionRepository, synchronizer);
	}

	NotionConnection activeConnection() {
		return connectionRepository.save(
				NotionConnection.connect("member-1", "ws-1", "워크스페이스", "bot-1", "token-1"));
	}

	@Nested
	class 수동_재동기화_시작 {

		@Test
		void 소유한_ACTIVE_커넥션이면_IN_PROGRESS으로_마킹하고_수집을_시작한다() {
			// given
			NotionConnection connection = activeConnection();

			// when
			syncService.startManualSync("member-1", connection.getId());

			// then
			assertThat(connection.getSyncStatus()).isEqualTo(SyncStatus.IN_PROGRESS);
			assertThat(synchronizer.startedConnectionIds).containsExactly(connection.getId());
		}

		@Test
		void 없는_커넥션이면_ConnectionNotFoundException을_던지고_수집하지_않는다() {
			// when & then
			assertThatThrownBy(() -> syncService.startManualSync("member-1", "unknown"))
					.isInstanceOf(ConnectionNotFoundException.class);
			assertThat(synchronizer.startedConnectionIds).isEmpty();
		}

		@Test
		void 타인의_커넥션이면_ConnectionAccessDeniedException을_던지고_수집하지_않는다() {
			// given
			NotionConnection connection = activeConnection();

			// when & then
			assertThatThrownBy(() -> syncService.startManualSync("member-2", connection.getId()))
					.isInstanceOf(ConnectionAccessDeniedException.class);
			assertThat(synchronizer.startedConnectionIds).isEmpty();
		}

		@Test
		void 이미_수집_중이면_ConnectionSyncInProgressException을_던지고_수집을_중복_시작하지_않는다() {
			// given
			NotionConnection connection = activeConnection();
			syncService.startManualSync("member-1", connection.getId());

			// when & then
			assertThatThrownBy(() -> syncService.startManualSync("member-1", connection.getId()))
					.isInstanceOf(ConnectionSyncInProgressException.class);
			assertThat(synchronizer.startedConnectionIds).containsExactly(connection.getId());
		}
	}

	@Nested
	class 연동_직후_자동_수집_시작 {

		@Test
		void 수집_중이_아니면_마킹하고_수집을_시작한다() {
			// given
			NotionConnection connection = activeConnection();

			// when
			syncService.startAutoSync(connection.getId());

			// then
			assertThat(connection.getSyncStatus()).isEqualTo(SyncStatus.IN_PROGRESS);
			assertThat(synchronizer.startedConnectionIds).containsExactly(connection.getId());
		}

		@Test
		void 이미_수집_중이면_예외_없이_조용히_건너뛴다() {
			// given
			NotionConnection connection = activeConnection();
			syncService.startAutoSync(connection.getId());

			// when
			syncService.startAutoSync(connection.getId());

			// then — 두 번째 호출은 수집을 다시 시작하지 않는다
			assertThat(synchronizer.startedConnectionIds).containsExactly(connection.getId());
		}
	}

	// 실제 수집 대신 호출만 기록한다 — 수집 로직 자체는 NotionPageSynchronizerTest가 검증
	static class RecordingSynchronizer extends NotionPageSynchronizer {

		final List<String> startedConnectionIds = new ArrayList<>();

		RecordingSynchronizer() {
			super(null, null, null);
		}

		@Override
		public void syncAsync(String connectionId) {
			startedConnectionIds.add(connectionId);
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
}
