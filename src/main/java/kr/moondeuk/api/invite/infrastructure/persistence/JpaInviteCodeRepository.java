package kr.moondeuk.api.invite.infrastructure.persistence;

import kr.moondeuk.api.invite.domain.InviteCode;
import kr.moondeuk.api.invite.domain.repository.InviteCodeRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;

import java.util.Optional;

@Repository
@RequiredArgsConstructor
public class JpaInviteCodeRepository implements InviteCodeRepository {

    private final InviteCodeJpaRepository inviteCodeJpaRepository;

    @Override
    public Optional<InviteCode> findByMemberId(String memberId) {
        return inviteCodeJpaRepository.findById(memberId);
    }

    @Override
    public Optional<InviteCode> findByCode(String code) {
        return inviteCodeJpaRepository.findByCode(code);
    }

    @Override
    public boolean existsByCode(String code) {
        return inviteCodeJpaRepository.existsByCode(code);
    }

    @Override
    public InviteCode save(InviteCode inviteCode) {
        return inviteCodeJpaRepository.save(inviteCode);
    }
}
