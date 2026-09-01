package kr.moondeuk.api.member.domain;

import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class MemberTest {

    @Nested
    class 회원_등록 {

        @Test
        void 프로바이더_외부식별자_이메일로_회원을_생성한다() {
            // given
            Email email = new Email("user@example.com");

            // when
            Member member = Member.register(LoginProvider.GOOGLE, "google-sub-123", email);

            // then
            assertThat(member.getMemberId()).isNotBlank();
            assertThat(member.getProvider()).isEqualTo(LoginProvider.GOOGLE);
            assertThat(member.getExternalSubject()).isEqualTo("google-sub-123");
            assertThat(member.getEmail()).isEqualTo(email);
            assertThat(member.getCreatedAt()).isNotNull();
        }

        @Test
        void 신규_회원은_온보딩_미완료_상태다() {
            // when
            Member member = Member.register(LoginProvider.GOOGLE, "google-sub-123", new Email("user@example.com"));

            // then
            assertThat(member.isOnboardCompleted()).isFalse();
        }

        @Test
        void 회원마다_고유한_식별자가_부여된다() {
            // when
            Member first = Member.register(LoginProvider.GOOGLE, "sub-1", new Email("a@example.com"));
            Member second = Member.register(LoginProvider.GOOGLE, "sub-2", new Email("b@example.com"));

            // then
            assertThat(first.getMemberId()).isNotEqualTo(second.getMemberId());
        }
    }

    @Nested
    class 온보딩_완료 {

        @Test
        void 온보딩을_완료하면_완료_상태가_된다() {
            // given
            Member member = Member.register(LoginProvider.GOOGLE, "sub-1", new Email("user@example.com"));

            // when
            member.completeOnboarding();

            // then
            assertThat(member.isOnboardCompleted()).isTrue();
        }

        @Test
        void 이미_완료된_회원이_다시_완료해도_완료_상태가_유지된다() {
            // given
            Member member = Member.register(LoginProvider.GOOGLE, "sub-1", new Email("user@example.com"));
            member.completeOnboarding();

            // when
            member.completeOnboarding();

            // then
            assertThat(member.isOnboardCompleted()).isTrue();
        }
    }

    @Nested
    class 이메일_갱신 {

        @Test
        void 이메일을_새_값으로_갱신한다() {
            // given
            Member member = Member.register(LoginProvider.GOOGLE, "sub-1", new Email("old@example.com"));

            // when
            member.updateEmail(new Email("new@example.com"));

            // then
            assertThat(member.getEmail()).isEqualTo(new Email("new@example.com"));
        }
    }

    @Nested
    class 약관_동의 {

        @Test
        void 신규_회원은_약관_미동의_상태다() {
            // when
            Member member = Member.register(LoginProvider.GOOGLE, "sub-1", new Email("user@example.com"));

            // then
            assertThat(member.isTermsAgreed()).isFalse();
            assertThat(member.getTermsAgreedAt()).isNull();
            assertThat(member.getTermsVersion()).isNull();
            assertThat(member.hasAgreedTo("2026-08-05")).isFalse();
        }

        @Test
        void 약관에_동의하면_동의_상태와_버전_시각이_기록된다() {
            // given
            Member member = Member.register(LoginProvider.GOOGLE, "sub-1", new Email("user@example.com"));

            // when
            member.agreeToTerms("2026-08-05");

            // then
            assertThat(member.isTermsAgreed()).isTrue();
            assertThat(member.getTermsVersion()).isEqualTo("2026-08-05");
            assertThat(member.getTermsAgreedAt()).isNotNull();
            assertThat(member.hasAgreedTo("2026-08-05")).isTrue();
        }

        @Test
        void 같은_버전에_다시_동의해도_최초_동의_시각이_유지된다() {
            // given
            Member member = Member.register(LoginProvider.GOOGLE, "sub-1", new Email("user@example.com"));
            member.agreeToTerms("2026-08-05");
            var firstAgreedAt = member.getTermsAgreedAt();

            // when
            member.agreeToTerms("2026-08-05");

            // then
            assertThat(member.getTermsAgreedAt()).isEqualTo(firstAgreedAt);
            assertThat(member.getTermsVersion()).isEqualTo("2026-08-05");
        }

        @Test
        void 새_버전에_동의하면_버전과_시각이_갱신된다() {
            // given
            Member member = Member.register(LoginProvider.GOOGLE, "sub-1", new Email("user@example.com"));
            member.agreeToTerms("2026-08-05");
            var firstAgreedAt = member.getTermsAgreedAt();

            // when
            member.agreeToTerms("2026-09-01");

            // then
            assertThat(member.getTermsVersion()).isEqualTo("2026-09-01");
            assertThat(member.getTermsAgreedAt()).isAfterOrEqualTo(firstAgreedAt);
            assertThat(member.hasAgreedTo("2026-09-01")).isTrue();
        }

        @Test
        void 동의한_버전이_현재_버전과_다르면_hasAgreedTo가_거짓이다() {
            // given
            Member member = Member.register(LoginProvider.GOOGLE, "sub-1", new Email("user@example.com"));
            member.agreeToTerms("2026-08-05");

            // when & then
            assertThat(member.hasAgreedTo("2026-09-01")).isFalse();
        }
    }

    @Nested
    class 탈퇴_및_복구 {

        @Test
        void 탈퇴하면_deletedAt이_기록되고_isWithdrawn이_참이다() {
            // given
            Member member = Member.register(LoginProvider.GOOGLE, "sub-1", new Email("a@b.com"));

            // when
            member.withdraw();

            // then
            assertThat(member.isWithdrawn()).isTrue();
            assertThat(member.getDeletedAt()).isNotNull();
        }

        @Test
        void 복구하면_deletedAt이_해제된다() {
            // given
            Member member = Member.register(LoginProvider.GOOGLE, "sub-1", new Email("a@b.com"));
            member.withdraw();

            // when
            member.restore();

            // then
            assertThat(member.isWithdrawn()).isFalse();
            assertThat(member.getDeletedAt()).isNull();
        }
    }
}
