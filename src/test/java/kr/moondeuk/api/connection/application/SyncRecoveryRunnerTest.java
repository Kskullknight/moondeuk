package kr.moondeuk.api.connection.application;

import kr.moondeuk.api.billing.application.GenerationBillingService;
import kr.moondeuk.api.billing.application.QuotaService;
import kr.moondeuk.api.billing.application.SubscriptionService;
import kr.moondeuk.api.billing.domain.ChargeMethod;
import kr.moondeuk.api.connection.domain.NotionConnection;
import kr.moondeuk.api.connection.domain.SyncStatus;
import kr.moondeuk.api.connection.repository.NotionConnectionRepository;
import kr.moondeuk.api.credit.application.CreditService;
import kr.moondeuk.api.credit.domain.CreditTransactionType;
import kr.moondeuk.api.credit.domain.repository.CreditTransactionRepository;
import kr.moondeuk.api.credit.domain.repository.MemberCreditRepository;
import kr.moondeuk.api.review.generation.domain.QuizGenerationJob;
import kr.moondeuk.api.review.generation.domain.QuizGenerationStatus;
import kr.moondeuk.api.review.generation.repository.QuizGenerationJobRepository;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class SyncRecoveryRunnerTest {

    // 빌링 서비스를 인메모리 크레딧으로 구성하는 팩토리 메서드
    private static GenerationBillingService billingServiceWith(InMemoryCreditRepository creditRepo,
                                                               InMemoryTransactionRepository txRepo) {
        SubscriptionService subscriptionService = mock(SubscriptionService.class);
        when(subscriptionService.isPremium(org.mockito.ArgumentMatchers.anyString())).thenReturn(false);
        QuotaService quotaService = mock(QuotaService.class);
        CreditService creditService = new CreditService(creditRepo, txRepo);
        return new GenerationBillingService(subscriptionService, quotaService, creditService);
    }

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
            GenerationBillingService billing = billingServiceWith(new InMemoryCreditRepository(), new InMemoryTransactionRepository());
            SyncRecoveryRunner runner = new SyncRecoveryRunner(repository, new InMemoryJobRepository(), billing);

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
                    java.util.List.of(new QuizGenerationJob.JobFile("page-1", "페이지1")), null);
            running.run();
            jobRepository.save(running);
            GenerationBillingService billing = billingServiceWith(new InMemoryCreditRepository(), new InMemoryTransactionRepository());
            SyncRecoveryRunner runner = new SyncRecoveryRunner(new InMemoryConnectionRepository(), jobRepository, billing);

            // when
            runner.recover();

            // then
            assertThat(running.getStatus()).isEqualTo(QuizGenerationStatus.FAILED);
        }

        @Test
        void CREDIT_과금된_미완료_잡은_크레딧을_환불하고_FAILED로_정리한다() {
            // given
            InMemoryCreditRepository creditRepo = new InMemoryCreditRepository();
            InMemoryTransactionRepository txRepo = new InMemoryTransactionRepository();
            creditRepo.set("member-1", 3); // 초기 잔액

            InMemoryJobRepository jobRepository = new InMemoryJobRepository();
            // CREDIT으로 차감된 3-파일 잡 — 아직 PENDING
            QuizGenerationJob job = QuizGenerationJob.start("member-1", "페이지1",
                    List.of(
                            new QuizGenerationJob.JobFile("f1", "파일1"),
                            new QuizGenerationJob.JobFile("f2", "파일2"),
                            new QuizGenerationJob.JobFile("f3", "파일3")
                    ), ChargeMethod.CREDIT);
            jobRepository.save(job);

            GenerationBillingService billing = billingServiceWith(creditRepo, txRepo);
            SyncRecoveryRunner runner = new SyncRecoveryRunner(new InMemoryConnectionRepository(), jobRepository, billing);

            // when
            runner.recover();

            // then — 잡 FAILED 정리
            assertThat(job.getStatus()).isEqualTo(QuizGenerationStatus.FAILED);
            // GENERATION_REFUND 트랜잭션이 잡 멱등 키로 기록되어야 한다
            assertThat(txRepo.countByType(CreditTransactionType.GENERATION_REFUND)).isEqualTo(1);
            // 잔액이 3 복구되어 6이 되어야 한다
            assertThat(creditRepo.balanceOf("member-1")).isEqualTo(6);
        }

        @Test
        void null_chargeMethod_레거시_잡은_크레딧을_건드리지_않는다() {
            // given
            InMemoryCreditRepository creditRepo = new InMemoryCreditRepository();
            InMemoryTransactionRepository txRepo = new InMemoryTransactionRepository();
            creditRepo.set("member-1", 5);

            InMemoryJobRepository jobRepository = new InMemoryJobRepository();
            // null chargeMethod — 이 배포 이전 레거시 잡
            QuizGenerationJob legacyJob = QuizGenerationJob.start("member-1", "페이지1",
                    List.of(new QuizGenerationJob.JobFile("f1", "파일1")), null);
            jobRepository.save(legacyJob);

            GenerationBillingService billing = billingServiceWith(creditRepo, txRepo);
            SyncRecoveryRunner runner = new SyncRecoveryRunner(new InMemoryConnectionRepository(), jobRepository, billing);

            // when
            runner.recover();

            // then — 잔액 변화 없음, GENERATION_REFUND 없음
            assertThat(creditRepo.balanceOf("member-1")).isEqualTo(5);
            assertThat(txRepo.countByType(CreditTransactionType.GENERATION_REFUND)).isZero();
            assertThat(legacyJob.getStatus()).isEqualTo(QuizGenerationStatus.FAILED);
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
        public List<QuizGenerationJob> findAllUnfinished() {
            return store.values().stream()
                    .filter(QuizGenerationJob::isUnfinished)
                    .toList();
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

    static class InMemoryCreditRepository implements MemberCreditRepository {

        private final Map<String, Integer> balances = new HashMap<>();

        void set(String memberId, int amount) {
            balances.put(memberId, amount);
        }

        @Override
        public int balanceOf(String memberId) {
            return balances.getOrDefault(memberId, 0);
        }

        @Override
        public void add(String memberId, int amount) {
            balances.merge(memberId, amount, Integer::sum);
        }

        @Override
        public boolean trySpend(String memberId, int amount) {
            int balance = balanceOf(memberId);
            if (balance < amount) return false;
            balances.put(memberId, balance - amount);
            return true;
        }

        @Override
        public void lockRow(String memberId) {
            // 단일 스레드 인메모리 페이크 — 잠금 불필요
        }
    }

    static class InMemoryTransactionRepository implements CreditTransactionRepository {

        private final List<kr.moondeuk.api.credit.domain.CreditTransaction> records = new ArrayList<>();

        @Override
        public boolean tryRecord(kr.moondeuk.api.credit.domain.CreditTransaction transaction) {
            records.add(transaction);
            return true;
        }

        @Override
        public void record(kr.moondeuk.api.credit.domain.CreditTransaction transaction) {
            records.add(transaction);
        }

        @Override
        public long countByMemberIdAndType(String memberId, CreditTransactionType type) {
            return records.stream().filter(t -> memberId.equals(t.getMemberId()) && type == t.getType()).count();
        }

        @Override
        public long countByMemberIdAndTypeForUpdate(String memberId, CreditTransactionType type) {
            return countByMemberIdAndType(memberId, type);
        }

        @Override
        public List<kr.moondeuk.api.credit.domain.CreditTransaction> findRecent(String memberId, int limit) {
            return List.of();
        }

        @Override
        public java.util.Optional<kr.moondeuk.api.credit.domain.CreditTransaction> findByTypeAndRefId(
                CreditTransactionType type, String refId) {
            return records.stream()
                    .filter(t -> type == t.getType() && refId.equals(t.getRefId()))
                    .findFirst();
        }

        long countByType(CreditTransactionType type) {
            return records.stream().filter(t -> type == t.getType()).count();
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
