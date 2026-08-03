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

class MemberOnboardingApiIntegrationTest extends AbstractApiIntegrationTest {

    @Autowired
    TokenService tokenService;

    @Nested
    class 온보딩_조회 {

        @Test
        void 신규_회원은_미완료를_반환한다() throws Exception {
            // given
            String accessToken = login("onboarding-get-new");

            // when & then
            mockMvc.perform(get("/api/members/me/onboarding")
                            .header("Authorization", "Bearer " + accessToken))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.onboardCompleted").value(false));
        }

        @Test
        void 토큰_없이_조회하면_401을_반환한다() throws Exception {
            // when & then
            mockMvc.perform(get("/api/members/me/onboarding"))
                    .andExpect(status().isUnauthorized());
        }

        @Test
        void 존재하지_않는_회원의_토큰으로_조회하면_404를_반환한다() throws Exception {
            // given
            String accessToken = tokenService.issueAccessToken("missing-member");

            // when & then
            mockMvc.perform(get("/api/members/me/onboarding")
                            .header("Authorization", "Bearer " + accessToken))
                    .andExpect(status().isNotFound())
                    .andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON))
                    .andExpect(jsonPath("$.detail").value("회원을 찾을 수 없습니다: missing-member"));
        }
    }

    @Nested
    class 온보딩_완료_처리 {

        @Test
        void 완료_처리하면_완료_상태를_반환하고_이후_조회에도_반영된다() throws Exception {
            // given
            String accessToken = login("onboarding-complete-new");

            // when & then
            mockMvc.perform(post("/api/members/me/onboarding/complete")
                            .header("Authorization", "Bearer " + accessToken))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.onboardCompleted").value(true));

            mockMvc.perform(get("/api/members/me/onboarding")
                            .header("Authorization", "Bearer " + accessToken))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.onboardCompleted").value(true));
        }

        @Test
        void 이미_완료된_회원이_다시_요청해도_200과_완료_상태를_반환한다() throws Exception {
            // given
            String accessToken = login("onboarding-complete-again");
            mockMvc.perform(post("/api/members/me/onboarding/complete")
                            .header("Authorization", "Bearer " + accessToken))
                    .andExpect(status().isOk());

            // when & then
            mockMvc.perform(post("/api/members/me/onboarding/complete")
                            .header("Authorization", "Bearer " + accessToken))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.onboardCompleted").value(true));
        }

        @Test
        void 토큰_없이_요청하면_401을_반환한다() throws Exception {
            // when & then
            mockMvc.perform(post("/api/members/me/onboarding/complete"))
                    .andExpect(status().isUnauthorized());
        }

        @Test
        void 존재하지_않는_회원의_토큰으로_요청하면_404를_반환한다() throws Exception {
            // given
            String accessToken = tokenService.issueAccessToken("missing-member");

            // when & then
            mockMvc.perform(post("/api/members/me/onboarding/complete")
                            .header("Authorization", "Bearer " + accessToken))
                    .andExpect(status().isNotFound())
                    .andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON))
                    .andExpect(jsonPath("$.detail").value("회원을 찾을 수 없습니다: missing-member"));
        }

        @Test
        void 완료_후_다시_로그인하면_로그인_응답에_완료_상태가_반영된다() throws Exception {
            // given
            String accessToken = login("onboarding-relogin");
            mockMvc.perform(post("/api/members/me/onboarding/complete")
                            .header("Authorization", "Bearer " + accessToken))
                    .andExpect(status().isOk());

            // when & then
            mockMvc.perform(post("/api/auth/google")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"idToken\":\"" + googleIdToken("onboarding-relogin") + "\"}"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.onboardCompleted").value(true));
        }
    }
}
