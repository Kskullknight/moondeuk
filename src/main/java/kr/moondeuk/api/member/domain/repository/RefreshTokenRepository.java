package kr.moondeuk.api.member.domain.repository;

import kr.moondeuk.api.member.domain.RefreshToken;

import java.util.Optional;

public interface RefreshTokenRepository {

    Optional<RefreshToken> findByTokenHash(String tokenHash);

    RefreshToken save(RefreshToken refreshToken);

    void delete(RefreshToken refreshToken);

    void deleteAllByMemberId(String memberId);
}
