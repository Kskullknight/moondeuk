package kr.moondeuk.api.member.application;

import kr.moondeuk.api.member.application.dto.LoginResult;
import kr.moondeuk.api.member.application.dto.VerifiedIdToken;
import kr.moondeuk.api.member.domain.AppleCredential;
import kr.moondeuk.api.member.domain.Email;
import kr.moondeuk.api.member.domain.LoginProvider;
import kr.moondeuk.api.member.domain.Member;
import kr.moondeuk.api.member.domain.repository.AppleCredentialRepository;
import kr.moondeuk.api.member.domain.repository.MemberRepository;
import kr.moondeuk.api.member.exception.TermsAgreementRequiredException;
import kr.moondeuk.api.member.exception.UnsupportedLoginProviderException;
import kr.moondeuk.api.shared.auth.TokenService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.ApplicationEventPublisher;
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
    private final ApplicationEventPublisher eventPublisher;
    private final AppleAuthClient appleAuthClient;
    private final AppleCredentialRepository appleCredentialRepository;
    private final String currentTermsVersion;

    public AuthService(List<IdTokenVerifier> verifiers,
                       MemberRepository memberRepository,
                       TokenService tokenService,
                       ApplicationEventPublisher eventPublisher,
                       AppleAuthClient appleAuthClient,
                       AppleCredentialRepository appleCredentialRepository,
                       @Value("${app.terms.current-version}") String currentTermsVersion) {
        this.verifiers = verifiers.stream()
                .collect(Collectors.toUnmodifiableMap(IdTokenVerifier::provider, Function.identity()));
        this.memberRepository = memberRepository;
        this.tokenService = tokenService;
        this.eventPublisher = eventPublisher;
        this.appleAuthClient = appleAuthClient;
        this.appleCredentialRepository = appleCredentialRepository;
        this.currentTermsVersion = currentTermsVersion;
    }

    @Transactional
    public LoginResult login(LoginProvider provider, String idToken, String agreedTermsVersion) {
        return login(provider, idToken, agreedTermsVersion, null);
    }

    @Transactional
    public LoginResult login(LoginProvider provider, String idToken, String agreedTermsVersion,
                             String appleAuthorizationCode) {
        return login(provider, idToken, agreedTermsVersion, appleAuthorizationCode, null);
    }

    // nonce: 애플 웹 로그인(Android, DEV-677)이 보내는 nonce 원문 — 검증은 프로바이더별 검증기가 한다
    @Transactional
    public LoginResult login(LoginProvider provider, String idToken, String agreedTermsVersion,
                             String appleAuthorizationCode, String nonce) {
        IdTokenVerifier verifier = verifiers.get(provider);
        if (verifier == null) {
            throw new UnsupportedLoginProviderException(provider);
        }
        VerifiedIdToken verified = verifier.verify(idToken, nonce);

        Member member = memberRepository
                .findByProviderAndExternalSubject(provider, verified.subject())
                .map(existing -> syncEmail(existing, verified))
                .orElseGet(() -> registerNewMember(provider, verified, agreedTermsVersion));

        if (provider == LoginProvider.APPLE && appleAuthorizationCode != null) {
            archiveAppleRefreshToken(member, appleAuthorizationCode, verified.clientId());
        }

        return new LoginResult(
                tokenService.issueAccessToken(member.getMemberId()),
                tokenService.issueRefreshToken(member.getMemberId()),
                member.isOnboardCompleted(),
                member.isWithdrawn(),
                member.hasAgreedTo(currentTermsVersion));
    }

    // 신규 가입 — 현재 약관에 동의한 경우에만 회원을 만든다(QA 2026-09-02).
    // 가입 1회성 초기화(예시 폴더 시드 DEV-394)가 구독하는 이벤트를 여기서만 발행한다.
    // 동기 리스너가 같은 트랜잭션에서 실행되므로 회원 생성·약관 동의·초기화는 원자적이다.
    private Member registerNewMember(LoginProvider provider, VerifiedIdToken verified,
                                     String agreedTermsVersion) {
        if (!currentTermsVersion.equals(agreedTermsVersion)) {
            throw new TermsAgreementRequiredException(currentTermsVersion);
        }
        Member member = Member.register(provider, verified.subject(), new Email(verified.email()));
        member.agreeToTerms(currentTermsVersion);
        Member saved = memberRepository.save(member);
        eventPublisher.publishEvent(new MemberRegisteredEvent(saved.getMemberId()));
        return saved;
    }

    // authorization code는 5분 만료라 로그인 시점에만 교환 가능 — 탈퇴 시 애플 연결 해제에 쓴다 (DEV-448)
    // 교환·revoke 는 토큰이 발급된 client_id 로 해야 해 함께 보관한다 (DEV-677)
    private void archiveAppleRefreshToken(Member member, String authorizationCode, String clientId) {
        appleAuthClient.exchangeRefreshToken(authorizationCode, clientId)
                .ifPresent(refreshToken -> appleCredentialRepository.save(
                        AppleCredential.archive(member.getMemberId(), refreshToken, clientId)));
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
