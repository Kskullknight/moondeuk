package kr.moondeuk.api.credit.api;

import com.jayway.jsonpath.JsonPath;
import kr.moondeuk.api.support.AbstractApiIntegrationTest;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class CreditAnnouncementControllerTest extends AbstractApiIntegrationTest {

    // tokenService.issueAccessToken("admin-fixture")로 subject가 정확히 "admin-fixture"인 JWT 발급
    // login()은 UUID memberId를 subject로 쓰므로 allowlist(admin-fixture)와 불일치한다.
    private void adminGrant(String targetMemberId, String message) throws Exception {
        String admin = tokenService.issueAccessToken("admin-fixture");
        String body = "{\"memberId\":\"" + targetMemberId + "\",\"amount\":10,"
                + "\"reasonCode\":\"GOODWILL\",\"memo\":\"감사\",\"refId\":\""
                + UUID.randomUUID() + "\",\"displayMessage\":" + message + "}";
        mockMvc.perform(post("/api/admin/credits/grant")
                        .header("Authorization", "Bearer " + admin)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk());
    }

    private String pending(String token) throws Exception {
        return mockMvc.perform(get("/api/members/me/credits/announcements")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
    }

    @Test
    void 고지_대상_증정은_조회되고_확인하면_사라진다() throws Exception {
        String token = login("credit-" + UUID.randomUUID());
        String memberId = subjectOf(token);
        adminGrant(memberId, "\"고마워요\"");

        String body = pending(token);
        assertThat(JsonPath.<java.util.List<Object>>read(body, "$.pending")).hasSize(1);
        int id = JsonPath.read(body, "$.pending[0].id");

        mockMvc.perform(post("/api/members/me/credits/announcements/acknowledge")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"ids\":[" + id + "]}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.acknowledged").value(1));

        assertThat(JsonPath.<java.util.List<Object>>read(pending(token), "$.pending")).isEmpty();
    }

    @Test
    void displayMessage_없는_증정은_고지되지_않는다() throws Exception {
        String token = login("credit-" + UUID.randomUUID());
        String memberId = subjectOf(token);
        adminGrant(memberId, "null");

        assertThat(JsonPath.<java.util.List<Object>>read(pending(token), "$.pending")).isEmpty();
    }

    @Test
    void 남의_고지는_확인할_수_없다() throws Exception {
        String owner = login("credit-" + UUID.randomUUID());
        adminGrant(subjectOf(owner), "\"고마워요\"");
        int id = JsonPath.read(pending(owner), "$.pending[0].id");

        String attacker = login("credit-" + UUID.randomUUID());
        mockMvc.perform(post("/api/members/me/credits/announcements/acknowledge")
                        .header("Authorization", "Bearer " + attacker)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"ids\":[" + id + "]}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.acknowledged").value(0));

        assertThat(JsonPath.<java.util.List<Object>>read(pending(owner), "$.pending")).hasSize(1);
    }
}
