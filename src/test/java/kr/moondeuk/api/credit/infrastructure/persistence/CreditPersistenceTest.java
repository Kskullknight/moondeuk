package kr.moondeuk.api.credit.infrastructure.persistence;

import kr.moondeuk.api.credit.domain.CreditBalances;
import kr.moondeuk.api.credit.domain.CreditBucket;
import kr.moondeuk.api.credit.domain.CreditTransaction;
import kr.moondeuk.api.credit.domain.CreditTransactionType;
import kr.moondeuk.api.credit.domain.repository.CreditTransactionRepository;
import kr.moondeuk.api.credit.domain.repository.MemberCreditRepository;
import kr.moondeuk.api.support.AbstractPersistenceTest;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import static org.assertj.core.api.Assertions.assertThat;

class CreditPersistenceTest extends AbstractPersistenceTest {

    @Autowired
    MemberCreditRepository creditRepository;

    @Autowired
    CreditTransactionRepository transactionRepository;

    @Test
    @DisplayName("잔액 upsert — 행이 없어도 생성되고, 버킷별로 따로 합산된다")
    void add_upsertsAndAccumulatesPerBucket() {
        creditRepository.add("m1", CreditBucket.PURCHASED, 5);
        creditRepository.add("m1", CreditBucket.PURCHASED, 5);
        creditRepository.add("m1", CreditBucket.SUBSCRIPTION, 3);

        assertThat(creditRepository.balancesOf("m1")).isEqualTo(new CreditBalances(3, 10));
    }

    @Test
    @DisplayName("잔액 없는 회원은 0/0")
    void balancesOf_missingRow_zero() {
        assertThat(creditRepository.balancesOf("nobody")).isEqualTo(CreditBalances.ZERO);
    }

    @Test
    @DisplayName("잠금 읽기 — 행이 없으면 0/0으로 만들고, 있으면 현재 잔액을 돌려준다")
    void lockBalances_createsRowAndReadsCurrent() {
        assertThat(creditRepository.lockBalances("m1")).isEqualTo(CreditBalances.ZERO);

        creditRepository.add("m1", CreditBucket.SUBSCRIPTION, 4);

        assertThat(creditRepository.lockBalances("m1")).isEqualTo(new CreditBalances(4, 0));
    }

    @Test
    @DisplayName("조건부 차감 — 두 버킷 모두 충분할 때만 함께 내리고, 한쪽이라도 부족하면 잔액 불변")
    void trySpend_conditionalAcrossBuckets() {
        creditRepository.add("m1", CreditBucket.SUBSCRIPTION, 3);
        creditRepository.add("m1", CreditBucket.PURCHASED, 2);

        assertThat(creditRepository.trySpend("m1", 3, 3)).isFalse();
        assertThat(creditRepository.balancesOf("m1")).isEqualTo(new CreditBalances(3, 2));
        assertThat(creditRepository.trySpend("m1", 3, 2)).isTrue();
        assertThat(creditRepository.balancesOf("m1")).isEqualTo(CreditBalances.ZERO);
    }

    @Test
    @DisplayName("구독 크레딧만 쓰는 차감은 회수 부채로 음수인 purchased 잔액에 막히지 않는다")
    void trySpend_subscriptionOnly_ignoresNegativePurchased() {
        creditRepository.add("m1", CreditBucket.SUBSCRIPTION, 5);
        creditRepository.add("m1", CreditBucket.PURCHASED, -4);

        assertThat(creditRepository.trySpend("m1", 2, 0)).isTrue();
        assertThat(creditRepository.balancesOf("m1")).isEqualTo(new CreditBalances(3, -4));
    }

    @Test
    @DisplayName("행 없는 회원 차감은 거부")
    void trySpend_missingRow_rejected() {
        assertThat(creditRepository.trySpend("nobody", 0, 1)).isFalse();
    }

    @Test
    @DisplayName("멱등 게이트 — 같은 (type, refId, bucket)은 첫 기록만 성공하고, 버킷이 다르면 따로 기록된다")
    void tryRecord_idempotentPerBucket() {
        assertThat(transactionRepository.tryRecord(refund(CreditBucket.PURCHASED))).isTrue();
        assertThat(transactionRepository.tryRecord(refund(CreditBucket.PURCHASED))).isFalse();
        assertThat(transactionRepository.tryRecord(refund(CreditBucket.SUBSCRIPTION))).isTrue();

        assertThat(transactionRepository.isRecorded(
                CreditTransactionType.GENERATION_REFUND, "job:j1", CreditBucket.SUBSCRIPTION)).isTrue();
        assertThat(transactionRepository.findAllByTypeAndRefId(CreditTransactionType.GENERATION_REFUND, "job:j1"))
                .extracting(CreditTransaction::getBucket)
                .containsExactlyInAnyOrder(CreditBucket.PURCHASED, CreditBucket.SUBSCRIPTION);
    }

    @Test
    @DisplayName("refId 없는 기록은 여러 건 가능(UNIQUE의 NULL 중복 허용) — 안전망 소멸용")
    void record_withoutRef_allowsMultiple() {
        transactionRepository.record(CreditTransaction.of(
                "m1", -1, CreditTransactionType.SUBSCRIPTION_EXPIRE, CreditBucket.SUBSCRIPTION, null));
        transactionRepository.record(CreditTransaction.of(
                "m1", -2, CreditTransactionType.SUBSCRIPTION_EXPIRE, CreditBucket.SUBSCRIPTION, null));

        assertThat(transactionRepository.countByMemberIdAndType("m1", CreditTransactionType.SUBSCRIPTION_EXPIRE))
                .isEqualTo(2);
    }

    @Test
    @DisplayName("최근 내역 — 최신순, limit 준수")
    void findRecent_ordersDescAndLimits() {
        transactionRepository.record(CreditTransaction.of(
                "m1", 5, CreditTransactionType.SIGNUP, CreditBucket.PURCHASED, "m1"));
        transactionRepository.record(CreditTransaction.of(
                "m1", -1, CreditTransactionType.GENERATION_SPEND, CreditBucket.PURCHASED, "job:j1"));
        transactionRepository.record(refund(CreditBucket.PURCHASED));

        var recent = transactionRepository.findRecent("m1", 2);

        assertThat(recent).hasSize(2);
        assertThat(recent.get(0).getType()).isEqualTo(CreditTransactionType.GENERATION_REFUND);
        assertThat(recent.get(1).getType()).isEqualTo(CreditTransactionType.GENERATION_SPEND);
    }

    private static CreditTransaction refund(CreditBucket bucket) {
        return CreditTransaction.of("m1", 1, CreditTransactionType.GENERATION_REFUND, bucket, "job:j1");
    }
}
