package kr.moondeuk.api.connection.application;

import kr.moondeuk.api.billing.application.GenerationBillingService;
import kr.moondeuk.api.billing.application.SubscriptionService;
import kr.moondeuk.api.connection.domain.NotionConnection;
import kr.moondeuk.api.connection.domain.SyncStatus;
import kr.moondeuk.api.connection.repository.NotionConnectionRepository;
import kr.moondeuk.api.credit.application.CreditService;
import kr.moondeuk.api.credit.application.CreditService.JobCharge;
import kr.moondeuk.api.credit.domain.CreditBalances;
import kr.moondeuk.api.credit.domain.CreditBucket;
import kr.moondeuk.api.credit.domain.CreditTransactionType;
import kr.moondeuk.api.credit.domain.repository.CreditTransactionRepository;
import kr.moondeuk.api.credit.domain.repository.MemberCreditRepository;
import kr.moondeuk.api.review.generation.domain.QuizGenerationJob;
import kr.moondeuk.api.review.generation.domain.QuizGenerationStatus;
import kr.moondeuk.api.review.generation.repository.QuizGenerationJobRepository;
import kr.moondeuk.api.review.quiz.domain.QuizFolder;
import kr.moondeuk.api.review.quiz.repository.QuizFolderRepository;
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
        // 무료 회원 — 프리미엄은 무차감(2026-10 개편)이라 선차감·환불 흐름을 보려면 무료여야 한다
        when(subscriptionService.isPremium(org.mockito.ArgumentMatchers.anyString())).thenReturn(false);
        CreditService creditService = new CreditService(creditRepo, txRepo);
        return new GenerationBillingService(subscriptionService, creditService);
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
            SyncRecoveryRunner runner = new SyncRecoveryRunner(repository, new InMemoryJobRepository(), billing, new NoOpFolderRepository());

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
            GenerationBillingService billing = billingServiceWith(new InMemoryCreditRepository(), new InMemoryTransactionRepository());
            SyncRecoveryRunner runner = new SyncRecoveryRunner(new InMemoryConnectionRepository(), jobRepository, billing, new NoOpFolderRepository());

            // when
            runner.recover();

            // then
            assertThat(running.getStatus()).isEqualTo(QuizGenerationStatus.FAILED);
        }

        @Test
        void 과금된_미완료_잡은_차감된_버킷으로_전량_환불하고_FAILED로_정리한다() {
            // given — 구독 크레딧 2 + 유효기간 없는 크레딧 4
            InMemoryCreditRepository creditRepo = new InMemoryCreditRepository();
            InMemoryTransactionRepository txRepo = new InMemoryTransactionRepository();
            creditRepo.set("member-1", new CreditBalances(2, 4));

            InMemoryJobRepository jobRepository = new InMemoryJobRepository();
            // 3-파일 잡 — 구독 2 + 유효기간 없는 1로 선차감된 채 아직 PENDING
            QuizGenerationJob job = QuizGenerationJob.start("member-1", "페이지1",
                    List.of(
                            new QuizGenerationJob.JobFile("f1", "파일1"),
                            new QuizGenerationJob.JobFile("f2", "파일2"),
                            new QuizGenerationJob.JobFile("f3", "파일3")
                    ));
            jobRepository.save(job);

            GenerationBillingService billing = billingServiceWith(creditRepo, txRepo);
            billing.charge("member-1", List.of(new JobCharge(job.getId(), 3)));
            assertThat(creditRepo.balancesOf("member-1")).isEqualTo(new CreditBalances(0, 3));
            SyncRecoveryRunner runner = new SyncRecoveryRunner(new InMemoryConnectionRepository(), jobRepository, billing, new NoOpFolderRepository());

            // when — 재기동 복구가 두 번 돌아도(정산 후 bulk-fail 전에 다시 죽은 경우) — 전량(3크레딧) 재정산
            runner.recover();
            billing.settle("member-1", job.getId(), 3);

            // then — 잡 FAILED 정리
            assertThat(job.getStatus()).isEqualTo(QuizGenerationStatus.FAILED);
            // GENERATION_REFUND 가 잡 멱등 키로 버킷별 1행씩만 기록되고
            assertThat(txRepo.countByType(CreditTransactionType.GENERATION_REFUND)).isEqualTo(2);
            // 잔액은 차감 전 그대로 — 왔던 버킷으로 돌아간다
            assertThat(creditRepo.balancesOf("member-1")).isEqualTo(new CreditBalances(2, 4));
        }

        @Test
        void 차감_내역이_없는_잡은_크레딧을_건드리지_않는다() {
            // given
            InMemoryCreditRepository creditRepo = new InMemoryCreditRepository();
            InMemoryTransactionRepository txRepo = new InMemoryTransactionRepository();
            creditRepo.set("member-1", new CreditBalances(0, 5));

            InMemoryJobRepository jobRepository = new InMemoryJobRepository();
            // 버킷 원장 도입(DEV-518) 이전에 시작된 잡 — 잡 ID로 남긴 차감 행이 없다(마이그레이션이 이미 정산)
            QuizGenerationJob legacyJob = QuizGenerationJob.start("member-1", "페이지1",
                    List.of(new QuizGenerationJob.JobFile("f1", "파일1")));
            jobRepository.save(legacyJob);

            GenerationBillingService billing = billingServiceWith(creditRepo, txRepo);
            SyncRecoveryRunner runner = new SyncRecoveryRunner(new InMemoryConnectionRepository(), jobRepository, billing, new NoOpFolderRepository());

            // when
            runner.recover();

            // then — 잔액 변화 없음, GENERATION_REFUND 없음
            assertThat(creditRepo.balancesOf("member-1")).isEqualTo(new CreditBalances(0, 5));
            assertThat(txRepo.countByType(CreditTransactionType.GENERATION_REFUND)).isZero();
            assertThat(legacyJob.getStatus()).isEqualTo(QuizGenerationStatus.FAILED);
        }
    }

    // 재생성 선점 해제만 쓰는 대역 — 이 테스트의 잡은 전부 GENERATE 라 호출되지 않는다
    static class NoOpFolderRepository implements QuizFolderRepository {

        @Override
        public QuizFolder save(QuizFolder folder) {
            return folder;
        }

        @Override
        public Optional<QuizFolder> findById(String folderId) {
            return Optional.empty();
        }

        @Override
        public List<QuizFolder> findAllByMemberId(String memberId) {
            return List.of();
        }

        @Override
        public void delete(QuizFolder folder) {
        }

        @Override
        public RegenerationState regenerationState(String folderId) {
            return new RegenerationState(null, null);
        }

        @Override
        public boolean claimRegeneration(String folderId, String jobId, java.time.Instant reportCompletedAt) {
            return false;
        }

        @Override
        public void releaseRegeneration(String folderId, String jobId) {
        }

        @Override
        public void markRegenerated(String folderId, java.time.Instant now) {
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
        public void deleteById(String jobId) {
            store.remove(jobId);
        }

        @Override
        public Optional<QuizGenerationJob> findById(String jobId) {
            return Optional.ofNullable(store.get(jobId));
        }

        @Override
        public int countFilesStartedSince(String memberId, java.time.Instant since) {
            return store.values().stream()
                    .filter(job -> job.getMemberId().equals(memberId))
                    .mapToInt(job -> job.getFiles().size())
                    .sum();
        }

        @Override
        public List<QuizGenerationJob> findAllUnfinished() {
            return store.values().stream()
                    .filter(QuizGenerationJob::isUnfinished)
                    .toList();
        }

        // 진행 중 동일 요청 중복 방지용 — 그 회원의 PENDING·RUNNING 잡
        @Override
        public List<QuizGenerationJob> findAllUnfinishedByMemberId(String memberId) {
            return store.values().stream()
                    .filter(job -> job.getMemberId().equals(memberId))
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

        private final Map<String, CreditBalances> balances = new HashMap<>();

        void set(String memberId, CreditBalances value) {
            balances.put(memberId, value);
        }

        @Override
        public CreditBalances balancesOf(String memberId) {
            return balances.getOrDefault(memberId, CreditBalances.ZERO);
        }

        @Override
        public CreditBalances lockBalances(String memberId) {
            // 단일 스레드 인메모리 페이크 — 잠금 불필요
            return balancesOf(memberId);
        }

        @Override
        public void add(String memberId, CreditBucket bucket, int amount) {
            CreditBalances current = balancesOf(memberId);
            balances.put(memberId, bucket == CreditBucket.SUBSCRIPTION
                    ? new CreditBalances(current.subscription() + amount, current.purchased())
                    : new CreditBalances(current.subscription(), current.purchased() + amount));
        }

        @Override
        public boolean trySpend(String memberId, int subscription, int purchased) {
            CreditBalances current = balancesOf(memberId);
            if (current.subscription() < subscription || (purchased > 0 && current.purchased() < purchased)) {
                return false;
            }
            balances.put(memberId, new CreditBalances(
                    current.subscription() - subscription, current.purchased() - purchased));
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
            if (isRecorded(transaction.getType(), transaction.getRefId(), transaction.getBucket())) {
                return false;
            }
            records.add(transaction);
            return true;
        }

        @Override
        public boolean isRecorded(CreditTransactionType type, String refId, CreditBucket bucket) {
            return records.stream().anyMatch(t -> type == t.getType() && bucket == t.getBucket()
                    && refId != null && refId.equals(t.getRefId()));
        }

        @Override
        public List<kr.moondeuk.api.credit.domain.CreditTransaction> findAllByTypeAndRefId(
                CreditTransactionType type, String refId) {
            return records.stream().filter(t -> type == t.getType() && refId.equals(t.getRefId())).toList();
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
