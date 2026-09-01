package kr.moondeuk.api.credit.application;

import kr.moondeuk.api.credit.domain.CreditTransaction;
import kr.moondeuk.api.credit.domain.CreditTransactionType;
import kr.moondeuk.api.credit.domain.repository.CreditTransactionRepository;
import kr.moondeuk.api.credit.domain.repository.MemberCreditRepository;
import kr.moondeuk.api.credit.exception.InsufficientCreditException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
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
        verify(creditRepository).add("m1", 5);
    }

    @Test
    @DisplayName("적립 — 이미 지급된 멱등 키면 잔액을 건드리지 않고 false")
    void grant_duplicate_skipsBalance() {
        when(transactionRepository.tryRecord(any())).thenReturn(false);

        boolean granted = creditService.grant("m1", CreditTransactionType.SIGNUP, "m1", 5);

        assertThat(granted).isFalse();
        verify(creditRepository, never()).add(any(), org.mockito.ArgumentMatchers.anyInt());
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
        verify(creditRepository).add("m1", -10);
    }

    @Test
    @DisplayName("회수 — 이미 회수한 멱등 키면 잔액을 건드리지 않고 false")
    void revoke_duplicate_skipsBalance() {
        when(transactionRepository.tryRecord(any())).thenReturn(false);

        boolean revoked = creditService.revoke("m1", CreditTransactionType.PURCHASE_REVOKE, "rc:evt-1", 10);

        assertThat(revoked).isFalse();
        verify(creditRepository, never()).add(any(), org.mockito.ArgumentMatchers.anyInt());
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
        verify(creditRepository).add("inviter", 5);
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
        verify(creditRepository, never()).add(any(), org.mockito.ArgumentMatchers.anyInt());
    }

    @Test
    @DisplayName("차감 — 잔액 이내면 차감하고 음수 원장을 남긴다")
    void spend_recordsNegativeLedger() {
        when(creditRepository.trySpend("m1", 3)).thenReturn(true);

        creditService.spend("m1", 3);

        ArgumentCaptor<CreditTransaction> captor = ArgumentCaptor.forClass(CreditTransaction.class);
        verify(transactionRepository).record(captor.capture());
        assertThat(captor.getValue().getAmount()).isEqualTo(-3);
        assertThat(captor.getValue().getType()).isEqualTo(CreditTransactionType.GENERATION_SPEND);
    }

    @Test
    @DisplayName("차감 — 잔액 부족이면 현재 잔액을 실어 예외")
    void spend_insufficient_throwsWithBalance() {
        when(creditRepository.trySpend("m1", 3)).thenReturn(false);
        when(creditRepository.balanceOf("m1")).thenReturn(1);

        assertThatThrownBy(() -> creditService.spend("m1", 3))
                .isInstanceOf(InsufficientCreditException.class)
                .satisfies(e -> {
                    InsufficientCreditException ex = (InsufficientCreditException) e;
                    assertThat(ex.getBalance()).isEqualTo(1);
                    assertThat(ex.getRequested()).isEqualTo(3);
                });
        verify(transactionRepository, never()).record(any());
    }
}
