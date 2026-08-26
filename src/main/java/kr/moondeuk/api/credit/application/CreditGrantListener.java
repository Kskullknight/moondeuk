package kr.moondeuk.api.credit.application;

import kr.moondeuk.api.credit.domain.CreditTransactionType;
import kr.moondeuk.api.invite.application.InviteRedeemedEvent;
import kr.moondeuk.api.member.application.MemberRegisteredEvent;
import lombok.RequiredArgsConstructor;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

// 크레딧 적립 계기 구독 — 동기 리스너라 발행 트랜잭션(가입·귀속)과 원자적으로 묶인다.
// 기존 데이터 소급은 V25 백필이 같은 멱등 키로 처리했다 — grant의 UNIQUE가 경계 중복을 막는다.
@Component
@RequiredArgsConstructor
public class CreditGrantListener {

    private final CreditService creditService;
    private final CreditProperties properties;

    @EventListener
    public void onMemberRegistered(MemberRegisteredEvent event) {
        creditService.grant(event.memberId(), CreditTransactionType.SIGNUP,
                event.memberId(), properties.signupBonus());
    }

    @EventListener
    public void onInviteRedeemed(InviteRedeemedEvent event) {
        String refId = "redemption:" + event.redemptionId();
        creditService.grant(event.inviteeMemberId(), CreditTransactionType.INVITE_INVITEE,
                refId, properties.inviteReward());
        // 초대자 보상 상한 — 이미 지급된 건수 기준(소급분 포함)
        if (creditService.grantCount(event.inviterMemberId(), CreditTransactionType.INVITE_INVITER)
                < properties.inviterRewardCap()) {
            creditService.grant(event.inviterMemberId(), CreditTransactionType.INVITE_INVITER,
                    refId, properties.inviteReward());
        }
    }
}
