package kr.moondeuk.api.invite.domain.repository;

import kr.moondeuk.api.invite.domain.InviteCode;

import java.util.Optional;

public interface InviteCodeRepository {

    Optional<InviteCode> findByMemberId(String memberId);

    Optional<InviteCode> findByCode(String code);

    boolean existsByCode(String code);

    InviteCode save(InviteCode inviteCode);
}
