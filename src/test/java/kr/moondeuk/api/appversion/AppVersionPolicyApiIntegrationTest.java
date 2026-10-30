package kr.moondeuk.api.appversion;

import kr.moondeuk.api.support.AbstractApiIntegrationTest;
import org.junit.jupiter.api.Test;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class AppVersionPolicyApiIntegrationTest extends AbstractApiIntegrationTest {

    // 앱은 로그인 화면보다 먼저(토큰 없이) 버전 정책을 확인한다
    @Test
    void 버전_정책은_로그인_없이_조회된다() throws Exception {
        mockMvc.perform(get("/api/app/version-policy"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.ios.minVersion").value("0.0.0"))
                .andExpect(jsonPath("$.android.minVersion").value("0.0.0"));
    }
}
