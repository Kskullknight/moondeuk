package kr.moondeuk.api.member.infrastructure.persistence;

import kr.moondeuk.api.member.domain.Email;
import kr.moondeuk.api.member.domain.LoginProvider;
import kr.moondeuk.api.member.domain.Member;
import kr.moondeuk.api.member.domain.RefreshToken;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import kr.moondeuk.api.support.AbstractPersistenceTest;

import java.time.Instant;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

class MemberPersistenceTest extends AbstractPersistenceTest {

    @Autowired
    JpaMemberRepository memberRepository;

    @Autowired
    JpaRefreshTokenRepository refreshTokenRepository;

    @Nested
    class 회원_저장과_조회 {

        @Test
        void 프로바이더와_외부식별자로_회원을_조회한다() {
            // given
            Member saved = memberRepository.save(
                    Member.register(LoginProvider.GOOGLE, "google-sub-1", new Email("user@example.com")));

            // when
            Optional<Member> found = memberRepository.findByProviderAndExternalSubject(
                    LoginProvider.GOOGLE, "google-sub-1");

            // then
            assertThat(found).isPresent();
            assertThat(found.get().getMemberId()).isEqualTo(saved.getMemberId());
            assertThat(found.get().getEmail()).isEqualTo(new Email("user@example.com"));
        }

        @Test
        void 없는_회원은_빈_값을_반환한다() {
            // when
            Optional<Member> found = memberRepository.findByProviderAndExternalSubject(
                    LoginProvider.GOOGLE, "unknown-sub");

            // then
            assertThat(found).isEmpty();
        }

        @Test
        void 회원_식별자로_회원을_조회한다() {
            // given
            Member saved = memberRepository.save(
                    Member.register(LoginProvider.GOOGLE, "google-sub-2", new Email("user2@example.com")));

            // when
            Optional<Member> found = memberRepository.findById(saved.getMemberId());

            // then
            assertThat(found).isPresent();
            assertThat(found.get().getExternalSubject()).isEqualTo("google-sub-2");
        }

        @Test
        void 없는_식별자는_빈_값을_반환한다() {
            // when
            Optional<Member> found = memberRepository.findById("unknown-member-id");

            // then
            assertThat(found).isEmpty();
        }
    }

    @Nested
    class 리프레시_토큰_저장과_조회 {

        @Test
        void 해시로_토큰을_조회한다() {
            // given
            refreshTokenRepository.save(
                    RefreshToken.issue("hash-1", "member-1", Instant.now().plusSeconds(3600)));

            // when
            Optional<RefreshToken> found = refreshTokenRepository.findByTokenHash("hash-1");

            // then
            assertThat(found).isPresent();
            assertThat(found.get().getMemberId()).isEqualTo("member-1");
        }

        @Test
        void 삭제한_토큰은_조회되지_않는다() {
            // given
            RefreshToken saved = refreshTokenRepository.save(
                    RefreshToken.issue("hash-2", "member-1", Instant.now().plusSeconds(3600)));

            // when
            refreshTokenRepository.delete(saved);

            // then
            assertThat(refreshTokenRepository.findByTokenHash("hash-2")).isEmpty();
        }
    }
}
