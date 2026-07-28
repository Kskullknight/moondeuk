package kr.moondeuk.api.member.application;

import kr.moondeuk.api.member.domain.Member;
import kr.moondeuk.api.member.domain.repository.MemberRepository;
import kr.moondeuk.api.member.exception.MemberNotFoundException;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class MemberOnboardingService {

    private final MemberRepository memberRepository;

    @Transactional(readOnly = true)
    public boolean getOnboarding(String memberId) {
        return loadMember(memberId).isOnboardCompleted();
    }

    @Transactional
    public boolean completeOnboarding(String memberId) {
        Member member = loadMember(memberId);
        member.completeOnboarding();
        return memberRepository.save(member).isOnboardCompleted();
    }

    private Member loadMember(String memberId) {
        return memberRepository.findById(memberId)
                .orElseThrow(() -> new MemberNotFoundException(memberId));
    }
}
