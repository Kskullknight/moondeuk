package kr.moondeuk.api.member.api;

import com.jayway.jsonpath.JsonPath;
import kr.moondeuk.api.member.domain.Member;
import kr.moondeuk.api.member.domain.repository.MemberRepository;
import kr.moondeuk.api.support.AbstractApiIntegrationTest;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MvcResult;

import java.time.Duration;
import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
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
            // 먼저 login()으로 가입+시드 정리를 끝내고, 아래 재로그인으로 토큰 쌍만 받는다
            login("withdraw-refresh-invalidate");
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

        @Test
        void 유예_기간_중_재로그인하면_삭제된_유저임을_확인할_수_있다() throws Exception {
            // given
            String token = login("withdraw-deleted-user");

            // when
            mockMvc.perform(delete("/api/members/me")
                            .header("Authorization", "Bearer " + token))
                    .andExpect(status().isNoContent());

            // then
            mockMvc.perform(post("/api/auth/google")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"idToken\":\"" + googleIdToken("withdraw-deleted-user") + "\"}"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.deleted").value(true));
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

            mockMvc.perform(get("/api/members/me/onboarding")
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
    class 유저_복구 {

        @Test
        void 유예기간중_탈퇴한_회원이면_계정을_복구할_수_있다()  throws Exception {
            // given
            String token = login("restore-user-ok");
            mockMvc.perform(delete("/api/members/me")
                            .header("Authorization", "Bearer " + token))
                    .andExpect(status().isNoContent());
            MvcResult reloginResult = mockMvc.perform(post("/api/auth/google")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"idToken\":\"" + googleIdToken("restore-user-ok") + "\"}"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.deleted").value(true))   // 전제조건 가드
                    .andReturn();


            // when
            String relogin = JsonPath.read(reloginResult.getResponse().getContentAsString(), "$.accessToken");
            mockMvc.perform(patch("/api/members/me/restore")
                            .header("Authorization", "Bearer " + relogin))
                    .andExpect(status().isNoContent());

            // then
            mockMvc.perform(get("/api/members/me/onboarding")
                    .header("Authorization", "Bearer " + relogin))
                    .andExpect(status().isOk());
        }

        @Test
        void 유예기간이_지난_사용자는_계정을_복구할_수_없다() throws Exception {
            // given — 탈퇴 후 유예 기간(30일)이 지난 회원 (배치 하드 삭제 전 상태)
            String token = login("restore-expired-user");
            String memberId = subjectOf(token);
            mockMvc.perform(delete("/api/members/me")
                            .header("Authorization", "Bearer " + token))
                    .andExpect(status().isNoContent());

            Member member = memberRepository.findById(memberId).orElseThrow();
            ReflectionTestUtils.setField(member, "deletedAt",
                    Instant.now().minus(Duration.ofDays(31)));
            memberRepository.save(member);

            // 탈퇴 상태 재로그인은 가입 시드가 생기지 않고, login()의 시드 정리는
            // 탈퇴 회원 차단(401)에 걸리므로 시드 정리 없는 로그인을 쓴다
            String relogin = loginKeepingSeed("restore-expired-user");

            // when & then
            mockMvc.perform(patch("/api/members/me/restore")
                            .header("Authorization", "Bearer " + relogin))
                    .andExpect(status().isConflict())
                    .andExpect(jsonPath("$.code").value("RESTORE_GRACE_PERIOD_EXPIRED"));
        }

        @Test
        void 탈퇴한_회원이_아닌_경우_복구_요청시_409_RESTORE_GRACE_PERIOD_EXPIRED를_반환한다()  throws Exception {
            // given — 탈퇴하지 않은 활성 회원
            String token = login("restore-active-user");

            // when & then
            mockMvc.perform(patch("/api/members/me/restore")
                            .header("Authorization", "Bearer " + token))
                    .andExpect(status().isConflict())
                    .andExpect(jsonPath("$.code").value("MEMBER_NOT_WITHDRAWN"));
        }

    }
}
