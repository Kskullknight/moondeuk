package kr.moondeuk.api.shared.auth;

import kr.moondeuk.api.support.AbstractApiIntegrationTest;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class MemberAccessFilterApiIntegrationTest extends AbstractApiIntegrationTest {

    @Nested
    class 약관_미동의_회원_차단 {

        @Test
        void 미동의_회원이_일반_API를_호출하면_403_TERMS_NOT_AGREED를_반환한다() throws Exception {
            // given
            String accessToken = loginWithoutTermsAgreement("filter-unagreed");

            // when & then
            mockMvc.perform(get("/api/members/me/onboarding")
                            .header("Authorization", "Bearer " + accessToken))
                    .andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.code").value("TERMS_NOT_AGREED"));
        }

        @Test
        void 동의하면_차단이_풀린다() throws Exception {
            // given
            String accessToken = loginWithoutTermsAgreement("filter-agree-unlock");
            mockMvc.perform(get("/api/members/me/onboarding")
                            .header("Authorization", "Bearer " + accessToken))
                    .andExpect(status().isForbidden());

            // when
            agreeToCurrentTerms(accessToken);

            // then
            mockMvc.perform(get("/api/members/me/onboarding")
                            .header("Authorization", "Bearer " + accessToken))
                    .andExpect(status().isOk());
        }

        @Test
        void 미동의_회원도_탈퇴와_복구는_할_수_있다() throws Exception {
            // given — 계정 자기결정권: 동의 없이도 계정을 지우고 복구할 수 있어야 한다
            String accessToken = loginWithoutTermsAgreement("filter-withdraw-restore");

            // when & then
            mockMvc.perform(delete("/api/members/me")
                            .header("Authorization", "Bearer " + accessToken))
                    .andExpect(status().isNoContent());

            mockMvc.perform(patch("/api/members/me/restore")
                            .header("Authorization", "Bearer " + accessToken))
                    .andExpect(status().isNoContent());
        }

        @Test
        void 미동의_회원도_약관_조회와_로그아웃은_할_수_있다() throws Exception {
            // given
            String accessToken = loginWithoutTermsAgreement("filter-exempt-paths");

            // when & then — 동의하러 가는 길(terms)과 인증 경로(auth)는 열려 있어야 한다
            mockMvc.perform(get("/api/members/me/terms")
                            .header("Authorization", "Bearer " + accessToken))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.termsAgreed").value(false));

            mockMvc.perform(post("/api/auth/logout")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"refreshToken\":\"unknown\"}"))
                    .andExpect(status().isNoContent());
        }
    }
}
