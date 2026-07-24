package kr.moondeuk.api.connection.application;

import kr.moondeuk.api.connection.domain.NotionConnection;
import kr.moondeuk.api.connection.domain.SyncStatus;
import kr.moondeuk.api.connection.domain.repository.NotionConnectionRepository;
import kr.moondeuk.api.review.generation.domain.QuizGenerationJob;
import kr.moondeuk.api.review.generation.domain.QuizGenerationStatus;
import kr.moondeuk.api.review.generation.repository.QuizGenerationJobRepository;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

class SyncRecoveryRunnerTest {

    @Nested
    class 재기동_정리 {

        @Test
        void IN_PROGRESS으로_잔류한_커넥션을_FAILED로_정리한다() {
            // given
            InMemoryConnectionRepository repository = new InMemoryConnectionRepository();
            NotionConnection stuck = repository.save(
                    NotionConnection.connect("member-1", "ws-1", "워크스페이스", "bot-1", "token-1"));
            stuck.startSync();
            NotionConnection idle = repository.save(
                    NotionConnection.connect("member-1", "ws-2", "워크스페이스2", "bot-2", "token-2"));
            SyncRecoveryRunner runner = new SyncRecoveryRunner(repository, new InMemoryJobRepository());

            // when
            runner.recover();

            // then
            assertThat(stuck.getSyncStatus()).isEqualTo(SyncStatus.FAILED);
            assertThat(idle.getSyncStatus()).isEqualTo(SyncStatus.NEVER_SYNCED);
        }

        @Test
        void 끝나지_않은_생성_잡도_FAILED로_정리한다() {
            // given
            InMemoryJobRepository jobRepository = new InMemoryJobRepository();
            QuizGenerationJob running = QuizGenerationJob.start("member-1", "페이지1",
                    java.util.List.of(new QuizGenerationJob.JobFile("page-1", "페이지1")));
            running.run();
            jobRepository.save(running);
            SyncRecoveryRunner runner = new SyncRecoveryRunner(new InMemoryConnectionRepository(), jobRepository);

            // when
            runner.recover();

            // then
            assertThat(running.getStatus()).isEqualTo(QuizGenerationStatus.FAILED);
        }
    }

    static class InMemoryJobRepository implements QuizGenerationJobRepository {

        private final Map<String, QuizGenerationJob> store = new HashMap<>();

        @Override
        public QuizGenerationJob save(QuizGenerationJob job) {
            store.put(job.getId(), job);
            return job;
        }

        @Override
        public Optional<QuizGenerationJob> findById(String jobId) {
            return Optional.ofNullable(store.get(jobId));
        }

        @Override
        public int markAllUnfinishedAsFailed() {
            List<QuizGenerationJob> unfinished = store.values().stream()
                    .filter(QuizGenerationJob::isUnfinished)
                    .toList();
            unfinished.forEach(job -> job.fail("서버가 재시작되어 작업이 중단되었습니다."));
            return unfinished.size();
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
            return Optional.empty();
        }

        @Override
        public List<NotionConnection> findAllByMemberId(String memberId) {
            return List.of();
        }

        @Override
        public int markSyncing(String connectionId) {
            return 0;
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
