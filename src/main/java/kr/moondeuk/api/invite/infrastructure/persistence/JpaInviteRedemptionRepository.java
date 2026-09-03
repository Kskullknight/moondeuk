package kr.moondeuk.api.invite.infrastructure.persistence;

import kr.moondeuk.api.invite.domain.InviteRedemption;
import kr.moondeuk.api.invite.domain.repository.InviteRedemptionRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;

@Repository
@RequiredArgsConstructor
public class JpaInviteRedemptionRepository implements InviteRedemptionRepository {

    private final InviteRedemptionJpaRepository inviteRedemptionJpaRepository;

    @Override
    public InviteRedemption save(InviteRedemption redemption) {
        return inviteRedemptionJpaRepository.save(redemption);
    }

    @Override
    public boolean existsByInviteeMemberId(String inviteeMemberId) {
        return inviteRedemptionJpaRepository.existsByInviteeMemberId(inviteeMemberId);
    }

    @Override
    public boolean existsByInviteeSubjectHash(String inviteeSubjectHash) {
        return inviteRedemptionJpaRepository.existsByInviteeSubjectHash(inviteeSubjectHash);
    }

    @Override
    public boolean existsByInviterMemberIdAndInviteeMemberId(String inviterMemberId, String inviteeMemberId) {
        return inviteRedemptionJpaRepository.existsByInviterMemberIdAndInviteeMemberId(inviterMemberId, inviteeMemberId);
    }

    @Override
    public long countByInviterMemberId(String inviterMemberId) {
        return inviteRedemptionJpaRepository.countByInviterMemberId(inviterMemberId);
    }
}
