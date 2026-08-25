package kr.moondeuk.api.invite.domain.repository;

import kr.moondeuk.api.invite.domain.InviteRedemption;

public interface InviteRedemptionRepository {

    InviteRedemption save(InviteRedemption redemption);

    boolean existsByInviteeMemberId(String inviteeMemberId);

    boolean existsByInviteeSubjectHash(String inviteeSubjectHash);

    long countByInviterMemberId(String inviterMemberId);
}
