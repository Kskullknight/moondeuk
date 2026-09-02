package kr.moondeuk.api.member.domain.repository;

import kr.moondeuk.api.member.domain.AppleCredential;

import java.util.Optional;

public interface AppleCredentialRepository {

    Optional<AppleCredential> findByMemberId(String memberId);

    // 같은 회원의 기존 토큰은 교체된다 (재로그인마다 새 refresh token 발급)
    AppleCredential save(AppleCredential appleCredential);

    void deleteByMemberId(String memberId);
}
