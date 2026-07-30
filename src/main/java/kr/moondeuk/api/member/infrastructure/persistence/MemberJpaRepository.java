package kr.moondeuk.api.member.infrastructure.persistence;

import kr.moondeuk.api.member.domain.LoginProvider;
import kr.moondeuk.api.member.domain.Member;
import org.springframework.data.jpa.repository.JpaRepository;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

public interface MemberJpaRepository extends JpaRepository<Member, String> {

    Optional<Member> findByProviderAndExternalSubject(LoginProvider provider, String externalSubject);

    // 하드 삭제 배치 용 — deletedAt이 기준 시각 이전인 탈퇴 회원 조회
    List<Member> findAllByDeletedAtBefore(Instant threshold);
}
