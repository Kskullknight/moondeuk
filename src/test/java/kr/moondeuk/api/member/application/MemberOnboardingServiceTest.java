package kr.moondeuk.api.member.application;

import kr.moondeuk.api.member.domain.Email;
import kr.moondeuk.api.member.domain.LoginProvider;
import kr.moondeuk.api.member.domain.Member;
import kr.moondeuk.api.member.domain.repository.MemberRepository;
import kr.moondeuk.api.member.exception.MemberNotFoundException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class MemberOnboardingServiceTest {

    InMemoryMemberRepository memberRepository;
    MemberOnboardingService memberOnboardingService;

    @BeforeEach
    void setUp() {
        memberRepository = new InMemoryMemberRepository();
        memberOnboardingService = new MemberOnboardingService(memberRepository);
    }

    private Member 회원_저장() {
        return memberRepository.save(
                Member.register(LoginProvider.GOOGLE, "google-sub-1", new Email("user@example.com")));
    }

    @Nested
    class 온보딩_조회 {

        @Test
        void 신규_회원은_미완료를_반환한다() {
            // given
            Member member = 회원_저장();

            // when
            boolean onboardCompleted = memberOnboardingService.getOnboarding(member.getMemberId());

            // then
            assertThat(onboardCompleted).isFalse();
        }

        @Test
        void 완료된_회원은_완료를_반환한다() {
            // given
            Member member = 회원_저장();
            member.completeOnboarding();

            // when
            boolean onboardCompleted = memberOnboardingService.getOnboarding(member.getMemberId());

            // then
            assertThat(onboardCompleted).isTrue();
        }

        @Test
        void 없는_회원을_조회하면_예외가_발생한다() {
            // when & then
            assertThatThrownBy(() -> memberOnboardingService.getOnboarding("unknown-member-id"))
                    .isInstanceOf(MemberNotFoundException.class);
        }
    }

    @Nested
    class 온보딩_완료_처리 {

        @Test
        void 온보딩을_완료_처리하면_완료_상태가_저장된다() {
            // given
            Member member = 회원_저장();

            // when
            boolean onboardCompleted = memberOnboardingService.completeOnboarding(member.getMemberId());

            // then
            assertThat(onboardCompleted).isTrue();
            assertThat(memberRepository.findById(member.getMemberId()).orElseThrow().isOnboardCompleted()).isTrue();
        }

        @Test
        void 이미_완료된_회원이_다시_요청해도_완료를_반환한다() {
            // given
            Member member = 회원_저장();
            memberOnboardingService.completeOnboarding(member.getMemberId());

            // when
            boolean onboardCompleted = memberOnboardingService.completeOnboarding(member.getMemberId());

            // then
            assertThat(onboardCompleted).isTrue();
        }

        @Test
        void 없는_회원을_완료_처리하면_예외가_발생한다() {
            // when & then
            assertThatThrownBy(() -> memberOnboardingService.completeOnboarding("unknown-member-id"))
                    .isInstanceOf(MemberNotFoundException.class);
        }
    }

    static class InMemoryMemberRepository implements MemberRepository {

        private final List<Member> store = new ArrayList<>();

        @Override
        public Optional<Member> findByProviderAndExternalSubject(LoginProvider provider, String externalSubject) {
            return store.stream()
                    .filter(m -> m.getProvider() == provider && m.getExternalSubject().equals(externalSubject))
                    .findFirst();
        }

        @Override
        public Optional<Member> findById(String memberId) {
            return store.stream()
                    .filter(m -> m.getMemberId().equals(memberId))
                    .findFirst();
        }

        @Override
        public Member save(Member member) {
            store.remove(member);
            store.add(member);
            return member;
        }
    }
}
