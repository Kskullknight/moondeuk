package kr.moondeuk.api.member.api;

import kr.moondeuk.api.shared.auth.TokenService;
import kr.moondeuk.api.support.AbstractApiIntegrationTest;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class MemberTermsApiIntegrationTest extends AbstractApiIntegrationTest {

    private static final String CURRENT_VERSION = "2026-08-05";

    @Autowired
    TokenService tokenService;

    private String agreeBody(String version) {
        return "{\"termsVersion\":\"" + version + "\"}";
    }

    @Nested
    class 약관_상태_조회 {

        @Test
        void 신규_회원은_미동의와_현재_버전을_반환한다() throws Exception {
            // given
            String accessToken = loginWithoutTermsAgreement("terms-get-new");

            // when & then
            mockMvc.perform(get("/api/members/me/terms")
                            .header("Authorization", "Bearer " + accessToken))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.termsAgreed").value(false))
                    .andExpect(jsonPath("$.currentVersion").value(CURRENT_VERSION));
        }

        @Test
        void 토큰_없이_조회하면_401을_반환한다() throws Exception {
            // when & then
            mockMvc.perform(get("/api/members/me/terms"))
                    .andExpect(status().isUnauthorized());
        }

        @Test
        void 존재하지_않는_회원의_토큰으로_조회하면_404를_반환한다() throws Exception {
            // given
            String accessToken = tokenService.issueAccessToken("missing-member");

            // when & then
            mockMvc.perform(get("/api/members/me/terms")
                            .header("Authorization", "Bearer " + accessToken))
                    .andExpect(status().isNotFound())
                    .andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON))
                    .andExpect(jsonPath("$.detail").value("회원을 찾을 수 없습니다: missing-member"));
        }
    }

    @Nested
    class 약관_동의_처리 {

        @Test
        void 현재_버전으로_동의하면_동의_상태를_반환하고_이후_조회에도_반영된다() throws Exception {
            // given
            String accessToken = loginWithoutTermsAgreement("terms-agree-new");

            // when & then
            mockMvc.perform(post("/api/members/me/terms/agree")
                            .header("Authorization", "Bearer " + accessToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(agreeBody(CURRENT_VERSION)))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.termsAgreed").value(true))
                    .andExpect(jsonPath("$.currentVersion").value(CURRENT_VERSION));

            mockMvc.perform(get("/api/members/me/terms")
                            .header("Authorization", "Bearer " + accessToken))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.termsAgreed").value(true));
        }

        @Test
        void 이미_동의한_회원이_다시_요청해도_200과_동의_상태를_반환한다() throws Exception {
            // given
            String accessToken = loginWithoutTermsAgreement("terms-agree-again");
            mockMvc.perform(post("/api/members/me/terms/agree")
                            .header("Authorization", "Bearer " + accessToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(agreeBody(CURRENT_VERSION)))
                    .andExpect(status().isOk());

            // when & then
            mockMvc.perform(post("/api/members/me/terms/agree")
                            .header("Authorization", "Bearer " + accessToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(agreeBody(CURRENT_VERSION)))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.termsAgreed").value(true));
        }

        @Test
        void 현재_버전과_다른_버전으로_동의하면_409와_현재_버전을_반환한다() throws Exception {
            // given
            String accessToken = loginWithoutTermsAgreement("terms-agree-mismatch");

            // when & then
            mockMvc.perform(post("/api/members/me/terms/agree")
                            .header("Authorization", "Bearer " + accessToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(agreeBody("2025-12-01")))
                    .andExpect(status().isConflict())
                    .andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON))
                    .andExpect(jsonPath("$.code").value("TERMS_VERSION_MISMATCH"))
                    .andExpect(jsonPath("$.currentVersion").value(CURRENT_VERSION));
        }

        @Test
        void termsVersion이_없으면_400을_반환한다() throws Exception {
            // given
            String accessToken = loginWithoutTermsAgreement("terms-agree-blank");

            // when & then
            mockMvc.perform(post("/api/members/me/terms/agree")
                            .header("Authorization", "Bearer " + accessToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{}"))
                    .andExpect(status().isBadRequest());
        }

        @Test
        void 토큰_없이_요청하면_401을_반환한다() throws Exception {
            // when & then
            mockMvc.perform(post("/api/members/me/terms/agree")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(agreeBody(CURRENT_VERSION)))
                    .andExpect(status().isUnauthorized());
        }

        @Test
        void 존재하지_않는_회원의_토큰으로_요청하면_404를_반환한다() throws Exception {
            // given
            String accessToken = tokenService.issueAccessToken("missing-member");

            // when & then
            mockMvc.perform(post("/api/members/me/terms/agree")
                            .header("Authorization", "Bearer " + accessToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(agreeBody(CURRENT_VERSION)))
                    .andExpect(status().isNotFound())
                    .andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON))
                    .andExpect(jsonPath("$.detail").value("회원을 찾을 수 없습니다: missing-member"));
        }

        @Test
        void 동의_후_다시_로그인하면_로그인_응답에_동의_상태가_반영된다() throws Exception {
            // given
            String accessToken = loginWithoutTermsAgreement("terms-relogin");
            mockMvc.perform(post("/api/members/me/terms/agree")
                            .header("Authorization", "Bearer " + accessToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(agreeBody(CURRENT_VERSION)))
                    .andExpect(status().isOk());

            // when & then — 재로그인 시 약관 화면을 건너뛸 수 있는 근거 값
            mockMvc.perform(post("/api/auth/google")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"idToken\":\"" + googleIdToken("terms-relogin") + "\"}"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.termsAgreed").value(true));
        }
    }
}
