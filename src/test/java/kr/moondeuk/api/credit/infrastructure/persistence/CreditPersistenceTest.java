package kr.moondeuk.api.credit.infrastructure.persistence;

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
    @DisplayName("잔액 upsert — 행이 없어도 생성되고, 두 번 적립하면 합산된다")
    void add_upsertsAndAccumulates() {
        creditRepository.add("m1", 5);
        creditRepository.add("m1", 5);

        assertThat(creditRepository.balanceOf("m1")).isEqualTo(10);
    }

    @Test
    @DisplayName("잔액 없는 회원은 0")
    void balanceOf_missingRow_zero() {
        assertThat(creditRepository.balanceOf("nobody")).isZero();
    }

    @Test
    @DisplayName("조건부 차감 — 잔액 이내면 차감 성공, 초과분은 거부되고 잔액 불변")
    void trySpend_conditional() {
        creditRepository.add("m1", 3);

        assertThat(creditRepository.trySpend("m1", 3)).isTrue();
        assertThat(creditRepository.trySpend("m1", 1)).isFalse();
        assertThat(creditRepository.balanceOf("m1")).isZero();
    }

    @Test
    @DisplayName("행 없는 회원 차감은 거부")
    void trySpend_missingRow_rejected() {
        assertThat(creditRepository.trySpend("nobody", 1)).isFalse();
    }

    @Test
    @DisplayName("적립 멱등 게이트 — 같은 (type, refId)는 첫 기록만 성공")
    void tryRecord_idempotent() {
        assertThat(transactionRepository.tryRecord(
                CreditTransaction.of("m1", 5, CreditTransactionType.SIGNUP, "m1"))).isTrue();
        assertThat(transactionRepository.tryRecord(
                CreditTransaction.of("m1", 5, CreditTransactionType.SIGNUP, "m1"))).isFalse();
        assertThat(transactionRepository.countByMemberIdAndType("m1", CreditTransactionType.SIGNUP)).isEqualTo(1);
    }

    @Test
    @DisplayName("refId 없는 차감 기록은 여러 건 가능(UNIQUE의 NULL 중복 허용)")
    void record_spendWithoutRef_allowsMultiple() {
        transactionRepository.record(
                CreditTransaction.of("m1", -1, CreditTransactionType.GENERATION_SPEND, null));
        transactionRepository.record(
                CreditTransaction.of("m1", -2, CreditTransactionType.GENERATION_SPEND, null));

        assertThat(transactionRepository.countByMemberIdAndType("m1", CreditTransactionType.GENERATION_SPEND))
                .isEqualTo(2);
    }

    @Test
    @DisplayName("최근 내역 — 최신순, limit 준수")
    void findRecent_ordersDescAndLimits() {
        transactionRepository.record(CreditTransaction.of("m1", 5, CreditTransactionType.SIGNUP, "m1"));
        transactionRepository.record(CreditTransaction.of("m1", -1, CreditTransactionType.GENERATION_SPEND, null));
        transactionRepository.record(CreditTransaction.of("m1", 1, CreditTransactionType.GENERATION_REFUND, "job:j1"));

        var recent = transactionRepository.findRecent("m1", 2);

        assertThat(recent).hasSize(2);
        assertThat(recent.get(0).getType()).isEqualTo(CreditTransactionType.GENERATION_REFUND);
        assertThat(recent.get(1).getType()).isEqualTo(CreditTransactionType.GENERATION_SPEND);
    }
}
