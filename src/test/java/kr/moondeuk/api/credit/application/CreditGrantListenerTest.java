package kr.moondeuk.api.credit.application;

import kr.moondeuk.api.credit.domain.CreditTransactionType;
import kr.moondeuk.api.invite.application.InviteRedeemedEvent;
import kr.moondeuk.api.member.application.MemberRegisteredEvent;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.any;

class CreditGrantListenerTest {

    private final CreditService creditService = mock(CreditService.class);
    private final CreditProperties properties = new CreditProperties(6, 5, 10, 15);
    private final CreditGrantListener listener = new CreditGrantListener(creditService, properties);

    @Test
    @DisplayName("가입 이벤트 — 기본 지급 크레딧을 memberId 멱등 키로 지급")
    void signup_grantsBonus() {
        listener.onMemberRegistered(new MemberRegisteredEvent("m1"));

        verify(creditService).grant("m1", CreditTransactionType.SIGNUP, "m1", 6);
    }

    @Test
    @DisplayName("초대 귀속 — 피초대자는 즉시 지급, 초대자는 상한 이내 원자 적립에 위임")
    void redeem_grantsInviteeAndDelegatesInviterWithinCap() {
        listener.onInviteRedeemed(new InviteRedeemedEvent("inviter", "invitee", 42L));

        verify(creditService).grant("invitee", CreditTransactionType.INVITE_INVITEE, "redemption:42", 5);
        // 상한 검사-후-지급 race를 막으려 리스너는 직접 count/grant 하지 않고 상한을 서비스에 넘긴다.
        verify(creditService).grantWithinCap("inviter", CreditTransactionType.INVITE_INVITER, "redemption:42", 5, 10);
        verify(creditService, never()).grant(eq("inviter"), eq(CreditTransactionType.INVITE_INVITER), anyString(), anyInt());
    }
}
