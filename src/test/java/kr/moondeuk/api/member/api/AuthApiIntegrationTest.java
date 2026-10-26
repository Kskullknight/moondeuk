package kr.moondeuk.api.member.api;

import com.jayway.jsonpath.JsonPath;
import kr.moondeuk.api.member.domain.LoginProvider;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import kr.moondeuk.api.support.AbstractApiIntegrationTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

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
    class 애플_웹_로그인 {

        static final String RAW_NONCE = "android-raw-nonce";
        // sha256 hex("android-raw-nonce") — 앱이 인가 요청 nonce 로 넣는 값
        static final String HASHED_NONCE = sha256Hex(RAW_NONCE);

        @Test
        void 서비스_ID_토큰과_nonce_원문이면_iOS_애플_회원과_같은_계정으로_로그인된다() throws Exception {
            // given — 같은 개발자 팀의 애플 sub 는 앱·웹이 같다
            MvcResult ios = mockMvc.perform(post("/api/auth/apple")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"idToken\":\"" + appleIdToken("apple-web-1", "web1@privaterelay.appleid.com")
                                    + "\",\"agreedTermsVersion\":\"" + currentTermsVersion + "\"}"))
                    .andExpect(status().isOk())
                    .andReturn();

            // when
            MvcResult android = mockMvc.perform(post("/api/auth/apple")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"idToken\":\""
                                    + appleWebIdToken("apple-web-1", "web1@privaterelay.appleid.com", HASHED_NONCE)
                                    + "\",\"nonce\":\"" + RAW_NONCE + "\"}"))
                    .andExpect(status().isOk())
                    .andReturn();

            // then
            assertThat(subjectOf(JsonPath.read(android.getResponse().getContentAsString(), "$.accessToken")))
                    .isEqualTo(subjectOf(JsonPath.read(ios.getResponse().getContentAsString(), "$.accessToken")));
        }

        @Test
        void 서비스_ID_토큰에_nonce가_없으면_401() throws Exception {
            // 커스텀 스킴 링크를 가로챈 앱은 nonce 원문이 없다
            mockMvc.perform(post("/api/auth/apple")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"idToken\":\""
                                    + appleWebIdToken("apple-web-2", "web2@privaterelay.appleid.com", HASHED_NONCE)
                                    + "\",\"agreedTermsVersion\":\"" + currentTermsVersion + "\"}"))
                    .andExpect(status().isUnauthorized());
            assertThat(memberRepository.findByProviderAndExternalSubject(LoginProvider.APPLE, "apple-web-2")).isEmpty();
        }

        @Test
        void 서비스_ID_토큰의_nonce가_다르면_401() throws Exception {
            mockMvc.perform(post("/api/auth/apple")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"idToken\":\""
                                    + appleWebIdToken("apple-web-3", "web3@privaterelay.appleid.com", HASHED_NONCE)
                                    + "\",\"nonce\":\"stolen-guess\","
                                    + "\"agreedTermsVersion\":\"" + currentTermsVersion + "\"}"))
                    .andExpect(status().isUnauthorized());
        }

        @Test
        void 콜백은_애플이_보낸_값을_앱_딥링크로_담은_복귀_페이지를_돌려준다() throws Exception {
            String html = mockMvc.perform(post("/api/auth/apple/callback")
                            .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                            .param("id_token", "header.payload.sig")
                            .param("code", "c1a2b3.0.abc")
                            .param("state", "state-123")
                            .param("user", "{\"name\":{\"firstName\":\"길동\"}}"))
                    .andExpect(status().isOk())
                    .andExpect(content().contentTypeCompatibleWith(MediaType.TEXT_HTML))
                    .andReturn().getResponse().getContentAsString();

            assertThat(html).contains("moondeuk://auth/apple?status=success&idToken=header.payload.sig"
                    + "&authorizationCode=c1a2b3.0.abc&state=state-123");
        }

        @Test
        void 사용자가_취소하면_애플_error를_reason으로_전달한다() throws Exception {
            String html = mockMvc.perform(post("/api/auth/apple/callback")
                            .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                            .param("error", "user_cancelled_authorize")
                            .param("state", "state-123"))
                    .andExpect(status().isOk())
                    .andReturn().getResponse().getContentAsString();

            assertThat(html).contains("moondeuk://auth/apple?status=error&reason=user_cancelled_authorize&state=state-123");
        }

        @Test
        void 토큰이_없으면_missing_token으로_전달한다() throws Exception {
            String html = mockMvc.perform(post("/api/auth/apple/callback")
                            .contentType(MediaType.APPLICATION_FORM_URLENCODED))
                    .andExpect(status().isOk())
                    .andReturn().getResponse().getContentAsString();

            assertThat(html).contains("moondeuk://auth/apple?status=error&reason=missing_token");
        }

        @Test
        void 외부_입력은_인코딩돼_페이지에_스크립트로_끼어들지_못한다() throws Exception {
            String html = mockMvc.perform(post("/api/auth/apple/callback")
                            .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                            .param("id_token", "t")
                            .param("state", "\");alert(1);//<script>a b"))
                    .andExpect(status().isOk())
                    .andReturn().getResponse().getContentAsString();

            assertThat(html).contains("state=%22%29%3Balert%281%29%3B%2F%2F%3Cscript%3Ea%20b")
                    .doesNotContain("alert(1)")
                    .doesNotContain("<script>a");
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

    private static String sha256Hex(String value) {
        try {
            return HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
