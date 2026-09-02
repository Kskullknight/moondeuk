package kr.moondeuk.api.member.infrastructure.persistence;

import kr.moondeuk.api.member.domain.AppleCredential;
import org.springframework.data.jpa.repository.JpaRepository;

public interface AppleCredentialJpaRepository extends JpaRepository<AppleCredential, String> {
}
