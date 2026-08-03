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
class StructuredLoggingIntegrationTest extends AbstractApiIntegrationTest {

    private static final Logger log = LoggerFactory.getLogger(StructuredLoggingIntegrationTest.class);

    @Test
    void 로그가_JSON_구조로_필수_필드를_포함한다(CapturedOutput output) {
        log.info("structured-logging-smoke");

        String line = output.getOut().lines()
                .filter(l -> l.contains("structured-logging-smoke"))
                .reduce((first, second) -> second).orElseThrow();
        assertThat(line).contains("\"@timestamp\"");
        assertThat(line).contains("\"level\":\"INFO\"");
        assertThat(line).contains("\"logger_name\":\"kr.moondeuk.api.shared.logging.StructuredLoggingIntegrationTest\"");
        assertThat(line).contains("\"message\":\"structured-logging-smoke\"");
    }

    @Test
    void 예외_로그에_stack_trace_필드가_포함된다(CapturedOutput output) {
        log.error("boom-with-exception", new IllegalStateException("test-cause"));

        String line = output.getOut().lines()
                .filter(l -> l.contains("boom-with-exception"))
                .reduce((first, second) -> second).orElseThrow();
        assertThat(line).contains("\"stack_trace\"");
        assertThat(line).contains("IllegalStateException");
    }
}
