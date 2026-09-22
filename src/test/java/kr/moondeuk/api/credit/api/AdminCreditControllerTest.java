package kr.moondeuk.api.credit.api;

import kr.moondeuk.api.support.AbstractApiIntegrationTest;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;

import java.util.UUID;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class AdminCreditControllerTest extends AbstractApiIntegrationTest {

    // "admin-fixture"를 JWT subject로 직접 발급 — login()은 UUID memberId를 subject로 쓰므로
    // allowlist(app.admin.member-ids=admin-fixture)와 일치시키려면 tokenService로 직접 발급해야 한다.
    private String adminToken() {
        return tokenService.issueAccessToken("admin-fixture");
    }

    private String grantBody(String memberId, int amount, String refId) {
        return "{\"memberId\":\"" + memberId + "\",\"amount\":" + amount
                + ",\"reasonCode\":\"GOODWILL\",\"memo\":\"감사\",\"refId\":\"" + refId
                + "\",\"displayMessage\":\"고마워요\"}";
    }

    @Test
    void allowlist에_없는_회원은_403() throws Exception {
        String outsider = login("credit-" + UUID.randomUUID());
        String target = subjectOf(login("credit-" + UUID.randomUUID()));

        mockMvc.perform(post("/api/admin/credits/grant")
                        .header("Authorization", "Bearer " + outsider)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(grantBody(target, 10, UUID.randomUUID().toString())))
                .andExpect(status().isForbidden());
    }

    @Test
    void 관리자는_증정에_성공한다() throws Exception {
        String admin = adminToken();
        String target = subjectOf(login("credit-" + UUID.randomUUID()));

        mockMvc.perform(post("/api/admin/credits/grant")
                        .header("Authorization", "Bearer " + admin)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(grantBody(target, 10, UUID.randomUUID().toString())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.granted").value(true));
    }

    @Test
    void 상한_초과는_400() throws Exception {
        String admin = adminToken();
        String target = subjectOf(login("credit-" + UUID.randomUUID()));

        mockMvc.perform(post("/api/admin/credits/grant")
                        .header("Authorization", "Bearer " + admin)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(grantBody(target, 16, UUID.randomUUID().toString())))
                .andExpect(status().isBadRequest());
    }

    @Test
    void 없는_회원은_404() throws Exception {
        String admin = adminToken();

        mockMvc.perform(post("/api/admin/credits/grant")
                        .header("Authorization", "Bearer " + admin)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(grantBody("no-such-member", 10, UUID.randomUUID().toString())))
                .andExpect(status().isNotFound());
    }
}
