package kr.moondeuk.api.member.application;

import kr.moondeuk.api.member.application.dto.LoginResult;
import kr.moondeuk.api.member.application.dto.VerifiedIdToken;
import kr.moondeuk.api.member.domain.Email;
import kr.moondeuk.api.member.domain.LoginProvider;
import kr.moondeuk.api.member.domain.Member;
import kr.moondeuk.api.member.domain.repository.MemberRepository;
import kr.moondeuk.api.member.exception.UnsupportedLoginProviderException;
import kr.moondeuk.api.shared.auth.TokenService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

@Service
public class AuthService {

    private final Map<LoginProvider, IdTokenVerifier> verifiers;
    private final MemberRepository memberRepository;
    private final TokenService tokenService;

    public AuthService(List<IdTokenVerifier> verifiers,
                       MemberRepository memberRepository,
                       TokenService tokenService) {
        this.verifiers = verifiers.stream()
                .collect(Collectors.toUnmodifiableMap(IdTokenVerifier::provider, Function.identity()));
        this.memberRepository = memberRepository;
        this.tokenService = tokenService;
    }

    @Transactional
    public LoginResult login(LoginProvider provider, String idToken) {
        IdTokenVerifier verifier = verifiers.get(provider);
        if (verifier == null) {
            throw new UnsupportedLoginProviderException(provider);
        }
        VerifiedIdToken verified = verifier.verify(idToken);

        Member member = memberRepository
                .findByProviderAndExternalSubject(provider, verified.subject())
                .map(existing -> restoreIfWithdrawn(existing))
                .map(existing -> syncEmail(existing, verified))
                .orElseGet(() -> memberRepository.save(
                        Member.register(provider, verified.subject(), new Email(verified.email()))));

        return new LoginResult(
                tokenService.issueAccessToken(member.getMemberId()),
                tokenService.issueRefreshToken(member.getMemberId()),
                member.isOnboardCompleted());
    }

    // 유예 기간(30일) 중 재로그인 = 자동 복구. 유예 경과 회원은 배치가 하드 삭제하므로
    // findByProviderAndExternalSubject에서 안 잡히고 신규 가입 경로를 탄다.
    private Member restoreIfWithdrawn(Member member) {
        if (member.isWithdrawn()) {
            member.restore();
            memberRepository.save(member);
        }
        return member;
    }

    private Member syncEmail(Member member, VerifiedIdToken verified) {
        Email email = new Email(verified.email());
        if (!email.equals(member.getEmail())) {
            member.updateEmail(email);
            memberRepository.save(member);
        }
        return member;
    }
}
