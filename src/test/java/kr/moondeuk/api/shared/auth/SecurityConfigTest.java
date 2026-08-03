package kr.moondeuk.api.shared.auth;

import org.junit.jupiter.api.Test;
import kr.moondeuk.api.support.AbstractApiIntegrationTest;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class SecurityConfigTest extends AbstractApiIntegrationTest {

    @Test
    void 헬스체크_엔드포인트는_인증_없이_UP을_응답한다() throws Exception {
        // when & then
        mockMvc.perform(get("/actuator/health"))
                .andExpect(status().isOk())
                .andExpect(content().string(org.hamcrest.Matchers.containsString("\"status\":\"UP\"")));
    }

    @Test
    void 헬스체크_외의_경로는_인증을_요구한다() throws Exception {
        // when & then
        mockMvc.perform(get("/quiz-folders"))
                .andExpect(status().isUnauthorized());
    }
}
