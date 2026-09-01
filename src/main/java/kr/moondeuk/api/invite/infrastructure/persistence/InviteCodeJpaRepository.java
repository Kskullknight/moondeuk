package kr.moondeuk.api.invite.infrastructure.persistence;

import kr.moondeuk.api.invite.domain.InviteCode;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

public interface InviteCodeJpaRepository extends JpaRepository<InviteCode, String> {

    Optional<InviteCode> findByCode(String code);

    boolean existsByCode(String code);
}
