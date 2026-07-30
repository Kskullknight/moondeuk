package kr.moondeuk.api.member.api;

import com.jayway.jsonpath.JsonPath;
import kr.moondeuk.api.member.domain.Member;
import kr.moondeuk.api.member.domain.repository.MemberRepository;
import kr.moondeuk.api.support.AbstractApiIntegrationTest;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class MemberWithdrawalApiIntegrationTest extends AbstractApiIntegrationTest {

    @Autowired
    MemberRepository memberRepository;

    @Nested
    class 회원_탈퇴 {

        @Test
        void 탈퇴하면_204를_반환한다() throws Exception {
            String token = login("withdraw-user-1");

            mockMvc.perform(delete("/api/members/me")
                            .header("Authorization", "Bearer " + token))
                    .andExpect(status().isNoContent());
        }

        @Test
        void 미인증이면_401이다() throws Exception {
            mockMvc.perform(delete("/api/members/me"))
                    .andExpect(status().isUnauthorized());
        }

        @Test
        void 탈퇴_후_deleted_at이_마킹된다() throws Exception {
            // given
            String accessToken = login("withdraw-deleted-at-check");
            String memberId = subjectOf(accessToken);

            // when
            mockMvc.perform(delete("/api/members/me")
                            .header("Authorization", "Bearer " + accessToken))
                    .andExpect(status().isNoContent());

            // then
            Member member = memberRepository.findById(memberId).orElseThrow();
            assertThat(member.isWithdrawn()).isTrue();
        }

        @Test
        void 탈퇴_후_리프레시_토큰이_무효화된다() throws Exception {
            // given — need both access token and refresh token
            MvcResult loginResult = mockMvc.perform(post("/api/auth/google")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"idToken\":\"" + googleIdToken("withdraw-refresh-invalidate") + "\"}"))
                    .andExpect(status().isOk())
                    .andReturn();
            String body = loginResult.getResponse().getContentAsString();
            String accessToken = JsonPath.read(body, "$.accessToken");
            String refreshToken = JsonPath.read(body, "$.refreshToken");

            // when — withdraw
            mockMvc.perform(delete("/api/members/me")
                            .header("Authorization", "Bearer " + accessToken))
                    .andExpect(status().isNoContent());

            // then — refresh token must be invalidated
            mockMvc.perform(post("/api/auth/refresh")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"refreshToken\":\"" + refreshToken + "\"}"))
                    .andExpect(status().isUnauthorized());
        }
    }

    @Nested
    class 탈퇴_후_접근_차단 {

        @Test
        void 탈퇴한_회원의_access_token으로_보호_리소스에_접근하면_401_MEMBER_WITHDRAWN이다() throws Exception {
            String token = login("withdrawn-user-2");
            mockMvc.perform(delete("/api/members/me")
                            .header("Authorization", "Bearer " + token))
                    .andExpect(status().isNoContent());

            mockMvc.perform(get("/api/members/me/settings")
                            .header("Authorization", "Bearer " + token))
                    .andExpect(status().isUnauthorized())
                    .andExpect(jsonPath("$.code").value("MEMBER_WITHDRAWN"));
        }

        @Test
        void 탈퇴한_회원이_다시_탈퇴_요청해도_401_MEMBER_WITHDRAWN이다() throws Exception {
            String token = login("withdrawn-user-3");
            mockMvc.perform(delete("/api/members/me")
                            .header("Authorization", "Bearer " + token))
                    .andExpect(status().isNoContent());

            mockMvc.perform(delete("/api/members/me")
                            .header("Authorization", "Bearer " + token))
                    .andExpect(status().isUnauthorized())
                    .andExpect(jsonPath("$.code").value("MEMBER_WITHDRAWN"));
        }
    }

    @Nested
    class 재로그인_자동_복구 {

        @Test
        void 유예_기간_중_재로그인하면_계정이_복구되고_기존_데이터에_접근할_수_있다() throws Exception {
            String token = login("restore-user-1");
            mockMvc.perform(delete("/api/members/me")
                            .header("Authorization", "Bearer " + token))
                    .andExpect(status().isNoContent());

            String newToken = login("restore-user-1");

            mockMvc.perform(get("/api/members/me/settings")
                            .header("Authorization", "Bearer " + newToken))
                    .andExpect(status().isOk());

            // verify deleted_at is cleared
            String memberId = subjectOf(newToken);
            Member member = memberRepository.findById(memberId).orElseThrow();
            assertThat(member.isWithdrawn()).isFalse();
        }
    }
}
