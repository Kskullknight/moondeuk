package kr.moondeuk.api.member.application;

import kr.moondeuk.api.member.application.dto.TermsStatusResult;
import kr.moondeuk.api.member.domain.Member;
import kr.moondeuk.api.member.domain.repository.MemberRepository;
import kr.moondeuk.api.member.exception.MemberNotFoundException;
import kr.moondeuk.api.member.exception.TermsVersionMismatchException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

// TODO(DEV-383 후속): 구버전 앱이 최신 약관 콘텐츠를 표시할 수단(약관 문서 URL/식별자 제공)이 없다.
//  버전 개정 시 구버전 앱 사용자는 409(currentVersion)만 받게 되므로, 약관 문서 제공 API 또는
//  최소 지원 앱 버전 운영이 필요하다.
@Service
public class MemberTermsService {

    private final MemberRepository memberRepository;
    private final String currentTermsVersion;

    public MemberTermsService(MemberRepository memberRepository,
                              @Value("${app.terms.current-version}") String currentTermsVersion) {
        this.memberRepository = memberRepository;
        this.currentTermsVersion = currentTermsVersion;
    }

    @Transactional(readOnly = true)
    public TermsStatusResult getTerms(String memberId) {
        Member member = loadMember(memberId);
        return new TermsStatusResult(member.hasAgreedTo(currentTermsVersion), currentTermsVersion);
    }

    // 사용자가 실제로 본 약관 버전을 요구한다 — 구버전 앱이 보지 않은 신판에 동의 처리되는 것을 막는다
    @Transactional
    public TermsStatusResult agreeToTerms(String memberId, String requestedVersion) {
        if (!currentTermsVersion.equals(requestedVersion)) {
            throw new TermsVersionMismatchException(requestedVersion, currentTermsVersion);
        }
        Member member = loadMember(memberId);
        member.agreeToTerms(currentTermsVersion);
        Member saved = memberRepository.save(member);
        return new TermsStatusResult(saved.hasAgreedTo(currentTermsVersion), currentTermsVersion);
    }

    private Member loadMember(String memberId) {
        return memberRepository.findById(memberId)
                .orElseThrow(() -> new MemberNotFoundException(memberId));
    }
}
