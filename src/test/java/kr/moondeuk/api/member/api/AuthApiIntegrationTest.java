package kr.moondeuk.api.member.api;

import com.jayway.jsonpath.JsonPath;
import kr.moondeuk.api.member.domain.LoginProvider;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import kr.moondeuk.api.support.AbstractApiIntegrationTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class AuthApiIntegrationTest extends AbstractApiIntegrationTest {

    @Nested
    class 구글_로그인 {

        @Test
        void 약관에_동의한_신규_사용자면_가입되고_토큰_쌍과_동의_상태를_반환한다() throws Exception {
            // given
            String idToken = googleIdToken("sub-login-1", "login1@example.com");

            // when & then
            mockMvc.perform(post("/api/auth/google")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"idToken\":\"" + idToken + "\","
                                    + "\"agreedTermsVersion\":\"" + currentTermsVersion + "\"}"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.accessToken").isNotEmpty())
                    .andExpect(jsonPath("$.refreshToken").isNotEmpty())
                    .andExpect(jsonPath("$.onboardCompleted").value(false))
                    .andExpect(jsonPath("$.termsAgreed").value(true));
        }

        @Test
        void 신규_사용자가_agreedTermsVersion_없이_로그인하면_428과_현재_버전을_반환하고_회원을_만들지_않는다() throws Exception {
            // given
            String idToken = googleIdToken("sub-login-no-terms", "no-terms@example.com");

            // when & then
            mockMvc.perform(post("/api/auth/google")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"idToken\":\"" + idToken + "\"}"))
                    .andExpect(status().isPreconditionRequired())
                    .andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON))
                    .andExpect(jsonPath("$.code").value("TERMS_AGREEMENT_REQUIRED"))
                    .andExpect(jsonPath("$.currentVersion").value(currentTermsVersion));
            assertThat(memberRepository.findByProviderAndExternalSubject(
                    LoginProvider.GOOGLE, "sub-login-no-terms")).isEmpty();
        }

        @Test
        void 신규_사용자가_구버전_약관으로_로그인하면_428을_반환한다() throws Exception {
            // given
            String idToken = googleIdToken("sub-login-old-terms", "old-terms@example.com");

            // when & then
            mockMvc.perform(post("/api/auth/google")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"idToken\":\"" + idToken + "\","
                                    + "\"agreedTermsVersion\":\"2025-12-01\"}"))
                    .andExpect(status().isPreconditionRequired())
                    .andExpect(jsonPath("$.code").value("TERMS_AGREEMENT_REQUIRED"))
                    .andExpect(jsonPath("$.currentVersion").value(currentTermsVersion));
            assertThat(memberRepository.findByProviderAndExternalSubject(
                    LoginProvider.GOOGLE, "sub-login-old-terms")).isEmpty();
        }

        @Test
        void 기존_회원은_agreedTermsVersion_없이도_로그인된다() throws Exception {
            // given
            loginTokens("sub-login-existing", "existing@example.com");

            // when & then — 재로그인은 오늘과 동일하게 동작하고 필드를 무시한다
            mockMvc.perform(post("/api/auth/google")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"idToken\":\""
                                    + googleIdToken("sub-login-existing", "existing@example.com") + "\"}"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.accessToken").isNotEmpty())
                    .andExpect(jsonPath("$.termsAgreed").value(true));
        }

        @Test
        void 위조된_ID_토큰이면_401을_반환한다() throws Exception {
            // when & then
            mockMvc.perform(post("/api/auth/google")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"idToken\":\"forged-token\"}"))
                    .andExpect(status().isUnauthorized());
        }
    }

    @Nested
    class 애플_로그인 {

        @Test
        void 약관에_동의한_신규_사용자면_가입되고_토큰_쌍과_동의_상태를_반환한다() throws Exception {
            // given
            String idToken = appleIdToken("apple-login-1", "login1@privaterelay.appleid.com");

            // when & then — authorizationCode는 탈퇴 시 애플 토큰 revoke 대비 계약(현재 미사용)
            mockMvc.perform(post("/api/auth/apple")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"idToken\":\"" + idToken + "\",\"authorizationCode\":\"auth-code\","
                                    + "\"agreedTermsVersion\":\"" + currentTermsVersion + "\"}"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.accessToken").isNotEmpty())
                    .andExpect(jsonPath("$.refreshToken").isNotEmpty())
                    .andExpect(jsonPath("$.onboardCompleted").value(false))
                    .andExpect(jsonPath("$.termsAgreed").value(true));
        }

        @Test
        void authorizationCode_없이도_로그인된다() throws Exception {
            // given
            String idToken = appleIdToken("apple-login-2", "login2@example.com");

            // when & then
            mockMvc.perform(post("/api/auth/apple")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"idToken\":\"" + idToken + "\","
                                    + "\"agreedTermsVersion\":\"" + currentTermsVersion + "\"}"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.accessToken").isNotEmpty());
        }

        @Test
        void 신규_사용자가_agreedTermsVersion_없이_로그인하면_428과_현재_버전을_반환하고_회원을_만들지_않는다() throws Exception {
            // given
            String idToken = appleIdToken("apple-login-no-terms", "no-terms@privaterelay.appleid.com");

            // when & then
            mockMvc.perform(post("/api/auth/apple")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"idToken\":\"" + idToken + "\"}"))
                    .andExpect(status().isPreconditionRequired())
                    .andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON))
                    .andExpect(jsonPath("$.code").value("TERMS_AGREEMENT_REQUIRED"))
                    .andExpect(jsonPath("$.currentVersion").value(currentTermsVersion));
            assertThat(memberRepository.findByProviderAndExternalSubject(
                    LoginProvider.APPLE, "apple-login-no-terms")).isEmpty();
        }

        @Test
        void 위조된_ID_토큰이면_401을_반환한다() throws Exception {
            // when & then
            mockMvc.perform(post("/api/auth/apple")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"idToken\":\"forged-token\"}"))
                    .andExpect(status().isUnauthorized());
        }

        @Test
        void 같은_이메일이라도_구글과_애플은_별도_회원이다() throws Exception {
            // 회원 식별 키는 (provider, external_subject) — 이메일 병합 정책은 미결(추후 결정)
            // given
            String email = "same@example.com";

            // when
            MvcResult google = mockMvc.perform(post("/api/auth/google")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"idToken\":\"" + googleIdToken("cross-sub", email) + "\","
                                    + "\"agreedTermsVersion\":\"" + currentTermsVersion + "\"}"))
                    .andExpect(status().isOk())
                    .andReturn();
            MvcResult apple = mockMvc.perform(post("/api/auth/apple")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"idToken\":\"" + appleIdToken("cross-sub", email) + "\","
                                    + "\"agreedTermsVersion\":\"" + currentTermsVersion + "\"}"))
                    .andExpect(status().isOk())
                    .andReturn();

            // then
            String googleMemberId = subjectOf(JsonPath.read(
                    google.getResponse().getContentAsString(), "$.accessToken"));
            String appleMemberId = subjectOf(JsonPath.read(
                    apple.getResponse().getContentAsString(), "$.accessToken"));
            assertThat(appleMemberId).isNotEqualTo(googleMemberId);
        }
    }

    @Nested
    class 보호_자원_접근 {

        @Test
        void 토큰_없이_접근하면_401을_반환한다() throws Exception {
            // when & then
            mockMvc.perform(get("/api/some-protected-resource"))
                    .andExpect(status().isUnauthorized());
        }

        @Test
        void 발급받은_액세스_토큰으로는_인증을_통과한다() throws Exception {
            // given — 미동의면 MemberAccessFilter가 403으로 막으므로 동의까지 마친다
            LoginTokens tokens = loginTokens("sub-access-1", "access1@example.com");
            agreeToCurrentTerms(tokens.accessToken());

            // when & then - 핸들러가 없는 경로라 404지만, 인증 자체는 통과(401 아님)
            mockMvc.perform(get("/api/some-protected-resource")
                            .header("Authorization", "Bearer " + tokens.accessToken()))
                    .andExpect(status().isNotFound());
        }
    }

    @Nested
    class 토큰_재발급 {

        @Test
        void 리프레시_토큰으로_새_토큰_쌍을_받는다() throws Exception {
            // given
            LoginTokens tokens = loginTokens("sub-refresh-1", "refresh1@example.com");
            String refreshToken = tokens.refreshToken();

            // when & then
            mockMvc.perform(post("/api/auth/refresh")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"refreshToken\":\"" + refreshToken + "\"}"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.accessToken").isNotEmpty())
                    .andExpect(jsonPath("$.refreshToken").isNotEmpty());
        }

        @Test
        void 한번_쓴_리프레시_토큰을_재사용하면_401을_반환한다() throws Exception {
            // given
            LoginTokens tokens = loginTokens("sub-refresh-2", "refresh2@example.com");
            String refreshToken = tokens.refreshToken();
            mockMvc.perform(post("/api/auth/refresh")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"refreshToken\":\"" + refreshToken + "\"}"))
                    .andExpect(status().isOk());

            // when & then
            mockMvc.perform(post("/api/auth/refresh")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"refreshToken\":\"" + refreshToken + "\"}"))
                    .andExpect(status().isUnauthorized());
        }
    }

    @Nested
    class 로그아웃 {

        @Test
        void 로그아웃하면_리프레시_토큰이_폐기된다() throws Exception {
            // given
            LoginTokens tokens = loginTokens("sub-logout-1", "logout1@example.com");
            String refreshToken = tokens.refreshToken();

            // when
            mockMvc.perform(post("/api/auth/logout")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"refreshToken\":\"" + refreshToken + "\"}"))
                    .andExpect(status().isNoContent());

            // then
            mockMvc.perform(post("/api/auth/refresh")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"refreshToken\":\"" + refreshToken + "\"}"))
                    .andExpect(status().isUnauthorized());
        }

        @Test
        void 존재하지_않는_토큰으로_로그아웃해도_성공한다() throws Exception {
            // when & then
            mockMvc.perform(post("/api/auth/logout")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"refreshToken\":\"unknown\"}"))
                    .andExpect(status().isNoContent());
        }
    }

    LoginTokens loginTokens(String subject, String email) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/auth/google")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"idToken\":\"" + googleIdToken(subject, email) + "\","
                                + "\"agreedTermsVersion\":\"" + currentTermsVersion + "\"}"))
                .andExpect(status().isOk())
                .andReturn();
        String body = result.getResponse().getContentAsString();
        LoginTokens tokens = new LoginTokens(
                JsonPath.read(body, "$.accessToken"), JsonPath.read(body, "$.refreshToken"));
        assertThat(tokens.accessToken()).isNotBlank();
        return tokens;
    }

    record LoginTokens(String accessToken, String refreshToken) {
    }
}
