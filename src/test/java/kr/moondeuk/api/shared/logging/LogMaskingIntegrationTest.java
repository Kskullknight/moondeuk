package kr.moondeuk.api.shared.logging;

import kr.moondeuk.api.support.AbstractApiIntegrationTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

import static org.assertj.core.api.Assertions.assertThat;

@ExtendWith(OutputCaptureExtension.class)
class LogMaskingIntegrationTest extends AbstractApiIntegrationTest {

    private static final Logger log = LoggerFactory.getLogger(LogMaskingIntegrationTest.class);

    @Test
    void Bearer_토큰이_마스킹된다(CapturedOutput output) {
        log.info("auth header dump: Authorization=Bearer eyJhbGciOiJSUzI1NiJ9.secretpayload.sig");

        assertThat(output.getOut()).doesNotContain("secretpayload");
        assertThat(output.getOut()).contains("Bearer ***");
    }

    @Test
    void 노션_시크릿이_마스킹된다(CapturedOutput output) {
        log.info("notion token=secret_abc-DEF-123456 refreshed, legacy=ntn_9988-xyz-XYZ");

        assertThat(output.getOut()).doesNotContain("secret_abc-DEF-123456");
        assertThat(output.getOut()).doesNotContain("ntn_9988-xyz-XYZ");
    }
}
