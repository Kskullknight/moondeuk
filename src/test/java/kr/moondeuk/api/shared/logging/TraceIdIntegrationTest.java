package kr.moondeuk.api.shared.logging;

import kr.moondeuk.api.shared.auth.TokenService;
import kr.moondeuk.api.support.AbstractApiIntegrationTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.test.web.servlet.MvcResult;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@ExtendWith(OutputCaptureExtension.class)
class TraceIdIntegrationTest extends AbstractApiIntegrationTest {

    @Autowired TokenService tokenService;

    @Test
    void 응답에_X_Trace_Id_헤더가_있고_로그의_traceId와_일치한다(CapturedOutput output) throws Exception {
        String accessToken = tokenService.issueAccessToken("member-trace");

        MvcResult result = mockMvc.perform(get("/api/exams")
                        .header("Authorization", "Bearer " + accessToken))
                .andExpect(status().isOk())
                .andReturn();

        String traceId = result.getResponse().getHeader("X-Trace-Id");
        assertThat(traceId).isNotBlank().hasSize(32);
        assertThat(output.getOut()).contains("\"traceId\":\"" + traceId + "\"");
    }
}
