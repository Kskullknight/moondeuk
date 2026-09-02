package kr.moondeuk.api.shared.observability;

import kr.moondeuk.api.support.AbstractApiIntegrationTest;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class PrometheusEndpointTest extends AbstractApiIntegrationTest {

    @Test
    void 프로메테우스_엔드포인트가_인증_없이_열리고_핵심_메트릭을_노출한다() throws Exception {
        String body = mockMvc.perform(get("/actuator/prometheus"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();

        // ADOT 사이드카가 긁어갈 최소 조건: JVM 메트릭 + 공통 태그 (APP_ENV 미설정 → dev 접미사)
        assertThat(body).contains("jvm_memory_used_bytes");
        assertThat(body).contains("application=\"moondeuk-api-dev\"");
    }
}
