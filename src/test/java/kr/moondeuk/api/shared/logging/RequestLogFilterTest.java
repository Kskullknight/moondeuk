package kr.moondeuk.api.shared.logging;

import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import static org.assertj.core.api.Assertions.assertThat;

@ExtendWith(OutputCaptureExtension.class)
class RequestLogFilterTest {

    private final RequestLogFilter filter = new RequestLogFilter();

    private void request(String method, String uri, int status) throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest(method, uri);
        MockHttpServletResponse response = new MockHttpServletResponse();
        response.setStatus(status);
        filter.doFilter(request, response, new MockFilterChain());
    }

    @Nested
    class 일반_요청 {

        @Test
        void 메서드_URI_상태코드를_한_줄로_남긴다(CapturedOutput output) throws Exception {
            // given
            String uri = "/api/exams";

            // when
            request("GET", uri, 200);

            // then
            assertThat(output.getOut()).contains("GET /api/exams 200");
        }
    }

    @Nested
    class actuator_요청 {

        @Test
        void 메트릭_스크래핑은_로그를_남기지_않는다(CapturedOutput output) throws Exception {
            // given
            String uri = "/actuator/prometheus";

            // when
            request("GET", uri, 200);

            // then
            assertThat(output.getOut()).doesNotContain("/actuator/prometheus");
        }

        @Test
        void 헬스체크는_로그를_남기지_않는다(CapturedOutput output) throws Exception {
            // given
            String uri = "/actuator/health";

            // when
            request("GET", uri, 200);

            // then
            assertThat(output.getOut()).doesNotContain("/actuator/health");
        }
    }
}
