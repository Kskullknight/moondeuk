package kr.moondeuk.api;

import java.nio.charset.StandardCharsets;
import java.util.Map;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.spi.LoggingEvent;
import ch.qos.logback.core.ConsoleAppender;
import net.logstash.logback.encoder.LogstashEncoder;
import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.Appender;
import ch.qos.logback.core.status.Status;
import ch.qos.logback.core.status.StatusUtil;
import com.github.loki4j.logback.Loki4jAppender;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.boot.logging.LoggingInitializationContext;
import org.springframework.boot.logging.logback.LogbackLoggingSystem;
import org.springframework.mock.env.MockEnvironment;

/**
 * logback-spring.xml의 loki 프로파일 결선 검증. Spring 컨텍스트도 Loki 서버도 필요 없다 —
 * Loki4j는 시작 시 연결하지 않고 첫 배치 전송 때만 연결한다.
 */
class LokiLoggingConfigTest {

	private final LogbackLoggingSystem loggingSystem =
			new LogbackLoggingSystem(getClass().getClassLoader());

	@AfterEach
	void restoreDefaultLogging() {
		// reset()으로 비워두면 같은 JVM의 OutputCapture 통합 테스트가 빈 stdout을 본다.
		// 프로파일 없이 다시 초기화해 기본(!dev → JSON 콘솔) 결선을 되돌린다.
		initialize();
	}

	@Test
	void lokiProfileAttachesStartedLoki4jAppenderToRoot() {
		initialize("dev", "loki");

		Appender<ILoggingEvent> appender = rootLogger().getAppender("LOKI");
		assertThat(appender).isInstanceOf(Loki4jAppender.class);
		assertThat(appender.isStarted()).isTrue();
		// WARN 이상이면 설정 오타까지 잡는다
		assertThat(new StatusUtil(loggerContext()).getHighestLevel(0)).isLessThan(Status.WARN);
	}

	@Test
	void withoutLokiProfileThereIsNoLokiAppender() {
		initialize("dev");

		assertThat(rootLogger().getAppender("LOKI")).isNull();
	}

	@Test
	void lokiProfileKeepsConsoleAppender() {
		initialize("dev", "loki");

		assertThat(rootLogger().getAppender("CONSOLE")).isNotNull();
	}

	@Test
	void lokiProfileWithoutDevKeepsJsonConsoleAppender() {
		initialize("loki");

		assertThat(rootLogger().getAppender("JSON")).isNotNull();
		assertThat(rootLogger().getAppender("LOKI")).isInstanceOf(Loki4jAppender.class);
	}

	// 생성 큐 워커(DEV-694)가 MDC 에 두는 큐·메시지·잡·파일·단위 ID 가 로그 줄에 실려야 jobId 로 찾을 수 있다 (DEV-695)
	@Test
	void jsonConsoleIncludesGenerationQueueMdcKeys() {
		initialize();
		LogstashEncoder encoder = (LogstashEncoder) ((ConsoleAppender<ILoggingEvent>) rootLogger().getAppender("JSON"))
				.getEncoder();
		LoggingEvent event = new LoggingEvent("test", rootLogger(), Level.INFO, "묶음 공개", null, null);
		event.setMDCPropertyMap(Map.of("queue", "filter", "messageId", "m-1", "jobId", "job-1", "fileId", "file-1",
				"unitId", "b-1", "other", "x"));

		String line = new String(encoder.encode(event), StandardCharsets.UTF_8);

		assertThat(line).contains("\"queue\":\"filter\"", "\"messageId\":\"m-1\"", "\"jobId\":\"job-1\"",
				"\"fileId\":\"file-1\"", "\"unitId\":\"b-1\"");
		assertThat(line).doesNotContain("\"other\"");
	}

	private void initialize(String... profiles) {
		MockEnvironment env = new MockEnvironment()
				.withProperty("loki.push-url", "http://localhost:3100/loki/api/v1/push")
				.withProperty("loki.env", "test");
		env.setActiveProfiles(profiles);
		// 같은 JVM에서 앞서 Spring 테스트가 로깅을 초기화했으면 initialize가 무시된다 — 표식을 지운다.
		loggingSystem.cleanUp();
		loggingSystem.beforeInitialize();
		loggingSystem.initialize(new LoggingInitializationContext(env), "classpath:logback-spring.xml", null);
	}

	private Logger rootLogger() {
		return loggerContext().getLogger(Logger.ROOT_LOGGER_NAME);
	}

	private LoggerContext loggerContext() {
		return (LoggerContext) LoggerFactory.getILoggerFactory();
	}
}
