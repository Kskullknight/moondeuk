package kr.moondeuk.api.credit.application;

import kr.moondeuk.api.credit.domain.CreditTransactionType;
import kr.moondeuk.api.invite.application.InviteRedeemedEvent;
import kr.moondeuk.api.member.application.MemberRegisteredEvent;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.any;

class CreditGrantListenerTest {

    private final CreditService creditService = mock(CreditService.class);
    private final CreditProperties properties = new CreditProperties(5, 5, 10);
    private final CreditGrantListener listener = new CreditGrantListener(creditService, properties);

    @Test
    @DisplayName("가입 이벤트 — 가입 보너스를 memberId 멱등 키로 지급")
    void signup_grantsBonus() {
        listener.onMemberRegistered(new MemberRegisteredEvent("m1"));

        verify(creditService).grant("m1", CreditTransactionType.SIGNUP, "m1", 5);
    }

    @Test
    @DisplayName("초대 귀속 — 피초대자·초대자 모두 redemption 멱등 키로 지급")
    void redeem_grantsBoth() {
        when(creditService.grantCount("inviter", CreditTransactionType.INVITE_INVITER)).thenReturn(0L);

        listener.onInviteRedeemed(new InviteRedeemedEvent("inviter", "invitee", 42L));

        verify(creditService).grant("invitee", CreditTransactionType.INVITE_INVITEE, "redemption:42", 5);
        verify(creditService).grant("inviter", CreditTransactionType.INVITE_INVITER, "redemption:42", 5);
    }

    @Test
    @DisplayName("초대자 보상 상한(10명) 도달 — 피초대자만 지급")
    void redeem_inviterCapReached_inviteeOnly() {
        when(creditService.grantCount("inviter", CreditTransactionType.INVITE_INVITER)).thenReturn(10L);

        listener.onInviteRedeemed(new InviteRedeemedEvent("inviter", "invitee", 43L));

        verify(creditService).grant("invitee", CreditTransactionType.INVITE_INVITEE, "redemption:43", 5);
        verify(creditService, never()).grant(eq("inviter"), eq(CreditTransactionType.INVITE_INVITER), anyString(), anyInt());
    }
}
