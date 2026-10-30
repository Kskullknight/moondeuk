package kr.moondeuk.api.member.application;

import kr.moondeuk.api.member.domain.Member;
import kr.moondeuk.api.member.domain.repository.AppleCredentialRepository;
import kr.moondeuk.api.member.domain.repository.MemberRepository;
import kr.moondeuk.api.member.domain.repository.RefreshTokenRepository;
import kr.moondeuk.api.member.exception.MemberNotFoundException;
import kr.moondeuk.api.member.exception.MemberNotWithdrawnException;
import kr.moondeuk.api.member.exception.RestoreGracePeriodExpiredException;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class MemberWithdrawalService {

    private final MemberRepository memberRepository;
    private final RefreshTokenRepository refreshTokenRepository;
    private final AppleCredentialRepository appleCredentialRepository;
    private final AppleAuthClient appleAuthClient;

    @Transactional
    public void withdraw(String memberId) {
        Member member = memberRepository.findById(memberId)
                .orElseThrow(() -> new MemberNotFoundException(memberId));
        member.withdraw();
        revokeAppleConnection(memberId);
        memberRepository.save(member);
        refreshTokenRepository.deleteAllByMemberId(memberId);
    }

    // 애플 정책: 계정 삭제 시 Sign in with Apple 연결도 해제 (DEV-448).
    // 소프트 삭제 즉시 revoke — 유예 중 복구하면 애플 로그인만 재인증하면 된다.
    private void revokeAppleConnection(String memberId) {
        appleCredentialRepository.findByMemberId(memberId)
                .ifPresent(credential -> {
                    appleAuthClient.revoke(credential.getRefreshToken(), credential.getClientId());
                    appleCredentialRepository.deleteByMemberId(memberId);
                });
    }

    public void restore(String memberId) {
        Member member = memberRepository.findById(memberId)
                .orElseThrow(() -> new MemberNotFoundException(memberId));
        try {
            member.restore();
        } catch (MemberNotWithdrawnException e) {
            throw new MemberNotWithdrawnException(memberId);
        } catch (RestoreGracePeriodExpiredException e){
            throw new RestoreGracePeriodExpiredException(memberId);
        }
        memberRepository.save(member);
    }
}
