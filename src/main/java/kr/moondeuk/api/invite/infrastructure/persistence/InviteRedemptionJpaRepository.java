package kr.moondeuk.api.invite.infrastructure.persistence;

import kr.moondeuk.api.invite.domain.InviteRedemption;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface InviteRedemptionJpaRepository extends JpaRepository<InviteRedemption, Long> {

    boolean existsByInviteeMemberId(String inviteeMemberId);

    boolean existsByInviteeSubjectHash(String inviteeSubjectHash);

    boolean existsByInviterMemberIdAndInviteeMemberId(String inviterMemberId, String inviteeMemberId);

    long countByInviterMemberId(String inviterMemberId);

    List<InviteRedemption> findAllByInviterMemberIdOrInviteeMemberId(String inviterMemberId, String inviteeMemberId);
}
