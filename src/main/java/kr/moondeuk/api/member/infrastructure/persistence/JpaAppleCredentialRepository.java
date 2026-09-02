package kr.moondeuk.api.member.infrastructure.persistence;

import kr.moondeuk.api.member.domain.AppleCredential;
import kr.moondeuk.api.member.domain.repository.AppleCredentialRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;

import java.util.Optional;

@Repository
@RequiredArgsConstructor
public class JpaAppleCredentialRepository implements AppleCredentialRepository {

    private final AppleCredentialJpaRepository appleCredentialJpaRepository;

    @Override
    public Optional<AppleCredential> findByMemberId(String memberId) {
        return appleCredentialJpaRepository.findById(memberId);
    }

    @Override
    public AppleCredential save(AppleCredential appleCredential) {
        return appleCredentialJpaRepository.save(appleCredential);
    }

    @Override
    public void deleteByMemberId(String memberId) {
        appleCredentialJpaRepository.deleteById(memberId);
    }
}
