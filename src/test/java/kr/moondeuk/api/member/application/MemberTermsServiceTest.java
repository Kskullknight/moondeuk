package kr.moondeuk.api.member.application;

import kr.moondeuk.api.member.application.dto.TermsStatusResult;
import kr.moondeuk.api.member.domain.Email;
import kr.moondeuk.api.member.domain.LoginProvider;
import kr.moondeuk.api.member.domain.Member;
import kr.moondeuk.api.member.domain.repository.MemberRepository;
import kr.moondeuk.api.member.exception.MemberNotFoundException;
import kr.moondeuk.api.member.exception.TermsVersionMismatchException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class MemberTermsServiceTest {

    private static final String CURRENT_VERSION = "2026-08-05";
    private static final String OLD_VERSION = "2025-12-01";

    InMemoryMemberRepository memberRepository;
    MemberTermsService memberTermsService;

    @BeforeEach
    void setUp() {
        memberRepository = new InMemoryMemberRepository();
        memberTermsService = new MemberTermsService(memberRepository, CURRENT_VERSION);
    }

    private Member 회원_저장() {
        return memberRepository.save(
                Member.register(LoginProvider.GOOGLE, "google-sub-1", new Email("user@example.com")));
    }

    @Nested
    class 약관_조회 {

        @Test
        void 신규_회원은_미동의와_현재_버전을_반환한다() {
            // given
            Member member = 회원_저장();

            // when
            TermsStatusResult result = memberTermsService.getTerms(member.getMemberId());

            // then
            assertThat(result.termsAgreed()).isFalse();
            assertThat(result.currentVersion()).isEqualTo(CURRENT_VERSION);
        }

        @Test
        void 현재_버전에_동의한_회원은_동의를_반환한다() {
            // given
            Member member = 회원_저장();
            member.agreeToTerms(CURRENT_VERSION);

            // when
            TermsStatusResult result = memberTermsService.getTerms(member.getMemberId());

            // then
            assertThat(result.termsAgreed()).isTrue();
        }

        @Test
        void 구버전에_동의한_회원은_미동의를_반환한다() {
            // given
            Member member = 회원_저장();
            member.agreeToTerms(OLD_VERSION);

            // when
            TermsStatusResult result = memberTermsService.getTerms(member.getMemberId());

            // then
            assertThat(result.termsAgreed()).isFalse();
            assertThat(result.currentVersion()).isEqualTo(CURRENT_VERSION);
        }

        @Test
        void 없는_회원을_조회하면_예외가_발생한다() {
            // when & then
            assertThatThrownBy(() -> memberTermsService.getTerms("unknown-member-id"))
                    .isInstanceOf(MemberNotFoundException.class);
        }
    }

    @Nested
    class 약관_동의_처리 {

        @Test
        void 현재_버전으로_동의하면_동의_상태가_저장된다() {
            // given
            Member member = 회원_저장();

            // when
            TermsStatusResult result = memberTermsService.agreeToTerms(member.getMemberId(), CURRENT_VERSION);

            // then
            assertThat(result.termsAgreed()).isTrue();
            Member saved = memberRepository.findById(member.getMemberId()).orElseThrow();
            assertThat(saved.isTermsAgreed()).isTrue();
            assertThat(saved.getTermsVersion()).isEqualTo(CURRENT_VERSION);
            assertThat(saved.getTermsAgreedAt()).isNotNull();
        }

        @Test
        void 이미_동의한_회원이_다시_동의해도_최초_동의_시각이_유지된다() {
            // given
            Member member = 회원_저장();
            memberTermsService.agreeToTerms(member.getMemberId(), CURRENT_VERSION);
            var firstAgreedAt = memberRepository.findById(member.getMemberId()).orElseThrow().getTermsAgreedAt();

            // when
            TermsStatusResult result = memberTermsService.agreeToTerms(member.getMemberId(), CURRENT_VERSION);

            // then
            assertThat(result.termsAgreed()).isTrue();
            assertThat(memberRepository.findById(member.getMemberId()).orElseThrow().getTermsAgreedAt())
                    .isEqualTo(firstAgreedAt);
        }

        @Test
        void 구버전에_동의했던_회원이_현재_버전으로_동의하면_버전이_갱신된다() {
            // given
            Member member = 회원_저장();
            member.agreeToTerms(OLD_VERSION);

            // when
            TermsStatusResult result = memberTermsService.agreeToTerms(member.getMemberId(), CURRENT_VERSION);

            // then
            assertThat(result.termsAgreed()).isTrue();
            assertThat(memberRepository.findById(member.getMemberId()).orElseThrow().getTermsVersion())
                    .isEqualTo(CURRENT_VERSION);
        }

        @Test
        void 현재_버전과_다른_버전으로_동의하면_예외가_발생한다() {
            // given
            Member member = 회원_저장();

            // when & then
            assertThatThrownBy(() -> memberTermsService.agreeToTerms(member.getMemberId(), OLD_VERSION))
                    .isInstanceOf(TermsVersionMismatchException.class);
            assertThat(memberRepository.findById(member.getMemberId()).orElseThrow().isTermsAgreed()).isFalse();
        }

        @Test
        void 없는_회원을_동의_처리하면_예외가_발생한다() {
            // when & then
            assertThatThrownBy(() -> memberTermsService.agreeToTerms("unknown-member-id", CURRENT_VERSION))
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
