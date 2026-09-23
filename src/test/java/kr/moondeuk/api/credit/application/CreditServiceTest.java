package kr.moondeuk.api.credit.application;

import kr.moondeuk.api.credit.application.CreditService.JobCharge;
import kr.moondeuk.api.credit.domain.CreditBalances;
import kr.moondeuk.api.credit.domain.CreditBucket;
import kr.moondeuk.api.credit.domain.CreditTransaction;
import kr.moondeuk.api.credit.domain.CreditTransactionType;
import kr.moondeuk.api.credit.domain.repository.CreditTransactionRepository;
import kr.moondeuk.api.credit.domain.repository.MemberCreditRepository;
import kr.moondeuk.api.credit.exception.InsufficientCreditException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class CreditServiceTest {

    private final MemberCreditRepository creditRepository = mock(MemberCreditRepository.class);
    private final CreditTransactionRepository transactionRepository = mock(CreditTransactionRepository.class);
    private final CreditService creditService = new CreditService(creditRepository, transactionRepository);

    @Test
    @DisplayName("적립 — 원장 기록 성공 시 잔액을 올리고 true")
    void grant_recordsAndAdds() {
        when(transactionRepository.tryRecord(any())).thenReturn(true);

        boolean granted = creditService.grant("m1", CreditTransactionType.SIGNUP, "m1", 5);

        assertThat(granted).isTrue();
        verify(creditRepository).add("m1", CreditBucket.PURCHASED, 5);
    }

    @Test
    @DisplayName("적립 — 이미 지급된 멱등 키면 잔액을 건드리지 않고 false")
    void grant_duplicate_skipsBalance() {
        when(transactionRepository.tryRecord(any())).thenReturn(false);

        boolean granted = creditService.grant("m1", CreditTransactionType.SIGNUP, "m1", 5);

        assertThat(granted).isFalse();
        verify(creditRepository, never()).add(any(), any(), anyInt());
    }

    @Test
    @DisplayName("회수 — 환불 정산: 음수 원장을 남기고 잔액을 내린다(음수 허용)")
    void revoke_recordsNegativeAndSubtracts() {
        when(transactionRepository.tryRecord(any())).thenReturn(true);

        boolean revoked = creditService.revoke("m1", CreditTransactionType.PURCHASE_REVOKE, "rc:evt-1", 10);

        assertThat(revoked).isTrue();
        ArgumentCaptor<CreditTransaction> captor = ArgumentCaptor.forClass(CreditTransaction.class);
        verify(transactionRepository).tryRecord(captor.capture());
        assertThat(captor.getValue().getAmount()).isEqualTo(-10);
        assertThat(captor.getValue().getType()).isEqualTo(CreditTransactionType.PURCHASE_REVOKE);
        verify(creditRepository).add("m1", CreditBucket.PURCHASED, -10);
    }

    @Test
    @DisplayName("회수 — 이미 회수한 멱등 키면 잔액을 건드리지 않고 false")
    void revoke_duplicate_skipsBalance() {
        when(transactionRepository.tryRecord(any())).thenReturn(false);

        boolean revoked = creditService.revoke("m1", CreditTransactionType.PURCHASE_REVOKE, "rc:evt-1", 10);

        assertThat(revoked).isFalse();
        verify(creditRepository, never()).add(any(), any(), anyInt());
    }

    @Test
    @DisplayName("상한 이내 적립 — 행 잠금 후 count가 상한 미만이면 지급")
    void grantWithinCap_belowCap_grants() {
        when(transactionRepository.countByMemberIdAndTypeForUpdate("inviter", CreditTransactionType.INVITE_INVITER))
                .thenReturn(9L);
        when(transactionRepository.tryRecord(any())).thenReturn(true);

        boolean granted = creditService.grantWithinCap(
                "inviter", CreditTransactionType.INVITE_INVITER, "redemption:1", 5, 10);

        assertThat(granted).isTrue();
        // count 검사 전에 반드시 행을 잠근다 — 검사-후-지급 race 차단
        org.mockito.InOrder order = org.mockito.Mockito.inOrder(creditRepository, transactionRepository);
        order.verify(creditRepository).lockRow("inviter");
        order.verify(transactionRepository).countByMemberIdAndTypeForUpdate("inviter", CreditTransactionType.INVITE_INVITER);
        verify(creditRepository).add("inviter", CreditBucket.PURCHASED, 5);
    }

    @Test
    @DisplayName("상한 이내 적립 — 상한 도달이면 잠금만 하고 지급하지 않는다")
    void grantWithinCap_atCap_skips() {
        when(transactionRepository.countByMemberIdAndTypeForUpdate("inviter", CreditTransactionType.INVITE_INVITER))
                .thenReturn(10L);

        boolean granted = creditService.grantWithinCap(
                "inviter", CreditTransactionType.INVITE_INVITER, "redemption:1", 5, 10);

        assertThat(granted).isFalse();
        verify(creditRepository).lockRow("inviter");
        verify(transactionRepository, never()).tryRecord(any());
        verify(creditRepository, never()).add(any(), any(), anyInt());
    }

    @Test
    @DisplayName("잡별 차감 — 구독 크레딧 먼저, 부족분은 유효기간 없는 크레딧에서. 잡마다 버킷별 SPEND 행을 남긴다")
    void spendForJobs_subscriptionFirstThenPurchased() {
        when(creditRepository.lockBalances("m1")).thenReturn(new CreditBalances(3, 4));
        when(creditRepository.trySpend("m1", 3, 2)).thenReturn(true);

        creditService.spendForJobs("m1", List.of(new JobCharge("j1", 2), new JobCharge("j2", 3)));

        verify(creditRepository).trySpend("m1", 3, 2);
        assertThat(recorded()).extracting(
                        CreditTransaction::getRefId, CreditTransaction::getBucket, CreditTransaction::getAmount)
                .containsExactly(
                        tuple("job:j1", CreditBucket.SUBSCRIPTION, -2),
                        tuple("job:j2", CreditBucket.SUBSCRIPTION, -1),
                        tuple("job:j2", CreditBucket.PURCHASED, -2));
        assertThat(recorded()).allMatch(tx -> tx.getType() == CreditTransactionType.GENERATION_SPEND);
    }

    @Test
    @DisplayName("잡별 차감 — 합계가 부족하면 차감 가능 잔액을 실어 예외, 한 건도 차감·기록하지 않는다")
    void spendForJobs_insufficientTotal_throwsWithoutSpending() {
        when(creditRepository.lockBalances("m1")).thenReturn(new CreditBalances(3, 1));

        assertThatThrownBy(() -> creditService.spendForJobs("m1", List.of(new JobCharge("j1", 5))))
                .isInstanceOf(InsufficientCreditException.class)
                .satisfies(e -> {
                    InsufficientCreditException ex = (InsufficientCreditException) e;
                    assertThat(ex.getBalance()).isEqualTo(4);
                    assertThat(ex.getRequested()).isEqualTo(5);
                });
        verify(creditRepository, never()).trySpend(any(), anyInt(), anyInt());
        verify(transactionRepository, never()).record(any());
    }

    @Test
    @DisplayName("잡별 차감 — 회수 부채(음수 purchased)는 차감 가능 잔액을 깎지 않는다")
    void spendForJobs_negativePurchased_stillSpendsSubscription() {
        when(creditRepository.lockBalances("m1")).thenReturn(new CreditBalances(5, -4));
        when(creditRepository.trySpend("m1", 2, 0)).thenReturn(true);

        creditService.spendForJobs("m1", List.of(new JobCharge("j1", 2)));

        verify(creditRepository).trySpend("m1", 2, 0);
    }

    @Test
    @DisplayName("환불 — 부분 환불은 유효기간 없는 크레딧부터 채우고 남는 만큼만 구독 크레딧으로 돌려준다")
    void refundJob_partial_purchasedFirst() {
        givenSpends("j1", 3, 2);
        when(transactionRepository.tryRecord(any())).thenReturn(true);

        creditService.refundJob("m1", "j1", 3);

        verify(creditRepository).add("m1", CreditBucket.PURCHASED, 2);
        verify(creditRepository).add("m1", CreditBucket.SUBSCRIPTION, 1);
    }

    @Test
    @DisplayName("환불 — 전량 환불은 차감된 버킷 그대로 돌아간다")
    void refundJob_full_returnsToOriginalBuckets() {
        givenSpends("j1", 3, 2);
        when(transactionRepository.tryRecord(any())).thenReturn(true);

        creditService.refundJob("m1", "j1", 5);

        verify(creditRepository).add("m1", CreditBucket.PURCHASED, 2);
        verify(creditRepository).add("m1", CreditBucket.SUBSCRIPTION, 3);
    }

    @Test
    @DisplayName("환불 — 이미 환불한 잡(멱등 키 충돌)은 잔액을 건드리지 않는다")
    void refundJob_duplicate_skipsBalance() {
        givenSpends("j1", 3, 2);
        when(transactionRepository.tryRecord(any())).thenReturn(false);

        creditService.refundJob("m1", "j1", 5);

        verify(creditRepository, never()).add(any(), any(), anyInt());
    }

    @Test
    @DisplayName("환불 — 차감 내역이 없는 잡·0 이하 수량은 아무것도 하지 않는다")
    void refundJob_noSpendsOrNothingToRefund_noop() {
        when(transactionRepository.findAllByTypeAndRefId(CreditTransactionType.GENERATION_SPEND, "job:j1"))
                .thenReturn(List.of());

        creditService.refundJob("m1", "j1", 2);
        creditService.refundJob("m1", "j1", 0);

        verify(transactionRepository, never()).tryRecord(any());
        verify(creditRepository, never()).add(any(), any(), anyInt());
    }

    @Test
    @DisplayName("구독 지급 — 미사용 구독 크레딧을 먼저 소멸시키고 새 기간분을 지급한다(이월 없음)")
    void renewSubscription_expiresRemainingThenGrants() {
        when(creditRepository.lockBalances("m1")).thenReturn(new CreditBalances(4, 7));
        when(transactionRepository.tryRecord(any())).thenReturn(true);

        boolean granted = creditService.renewSubscription("m1", "rc:evt-1", 10);

        assertThat(granted).isTrue();
        ArgumentCaptor<CreditTransaction> captor = ArgumentCaptor.forClass(CreditTransaction.class);
        verify(transactionRepository, org.mockito.Mockito.times(2)).tryRecord(captor.capture());
        assertThat(captor.getAllValues()).extracting(CreditTransaction::getType, CreditTransaction::getAmount)
                .containsExactly(
                        tuple(CreditTransactionType.SUBSCRIPTION_EXPIRE, -4),
                        tuple(CreditTransactionType.SUBSCRIPTION_GRANT, 10));
        verify(creditRepository).add("m1", CreditBucket.SUBSCRIPTION, -4);
        verify(creditRepository).add("m1", CreditBucket.SUBSCRIPTION, 10);
    }

    @Test
    @DisplayName("구독 지급 — 이미 지급된 이벤트면 소멸도 지급도 하지 않는다")
    void renewSubscription_duplicate_noop() {
        when(transactionRepository.isRecorded(
                CreditTransactionType.SUBSCRIPTION_GRANT, "rc:evt-1", CreditBucket.SUBSCRIPTION)).thenReturn(true);

        boolean granted = creditService.renewSubscription("m1", "rc:evt-1", 10);

        assertThat(granted).isFalse();
        verify(transactionRepository, never()).tryRecord(any());
        verify(creditRepository, never()).add(any(), any(), anyInt());
    }

    @Test
    @DisplayName("구독 소멸 — 남은 구독 크레딧 전부를 내리고 소멸량을 돌려준다. 유효기간 없는 크레딧은 그대로")
    void expireSubscription_clearsSubscriptionOnly() {
        when(creditRepository.lockBalances("m1")).thenReturn(new CreditBalances(6, 7));
        when(transactionRepository.tryRecord(any())).thenReturn(true);

        assertThat(creditService.expireSubscription("m1", "rc:evt-2")).isEqualTo(6);

        verify(creditRepository).add("m1", CreditBucket.SUBSCRIPTION, -6);
        verify(creditRepository, never()).add(any(), org.mockito.ArgumentMatchers.eq(CreditBucket.PURCHASED), anyInt());
    }

    @Test
    @DisplayName("구독 소멸 — 남은 게 없으면 원장도 남기지 않는다. refId 없는 안전망 소멸은 멱등 검사 없이 기록한다")
    void expireSubscription_emptyOrSafetyNet() {
        when(creditRepository.lockBalances("empty")).thenReturn(new CreditBalances(0, 7));
        when(creditRepository.lockBalances("stale")).thenReturn(new CreditBalances(2, 0));

        assertThat(creditService.expireSubscription("empty", "rc:evt-3")).isZero();
        assertThat(creditService.expireSubscription("stale", null)).isEqualTo(2);

        verify(transactionRepository, never()).tryRecord(any());
        assertThat(recorded()).extracting(CreditTransaction::getMemberId, CreditTransaction::getAmount)
                .containsExactly(tuple("stale", -2));
    }

    private void givenSpends(String jobId, int subscription, int purchased) {
        when(transactionRepository.findAllByTypeAndRefId(CreditTransactionType.GENERATION_SPEND, "job:" + jobId))
                .thenReturn(List.of(
                        CreditTransaction.of("m1", -subscription, CreditTransactionType.GENERATION_SPEND,
                                CreditBucket.SUBSCRIPTION, "job:" + jobId),
                        CreditTransaction.of("m1", -purchased, CreditTransactionType.GENERATION_SPEND,
                                CreditBucket.PURCHASED, "job:" + jobId)));
    }

    private List<CreditTransaction> recorded() {
        ArgumentCaptor<CreditTransaction> captor = ArgumentCaptor.forClass(CreditTransaction.class);
        verify(transactionRepository, org.mockito.Mockito.atLeast(0)).record(captor.capture());
        return captor.getAllValues();
    }
}
