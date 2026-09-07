package kr.moondeuk.api;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.LoggerContext;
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
	void resetLogging() {
		// LOKI 어펜더를 남겨두면 이후 테스트의 로그가 localhost:3100으로 재시도된다.
		((LoggerContext) LoggerFactory.getILoggerFactory()).reset();
		loggingSystem.cleanUp();
	}

	@Test
	void lokiProfileAttachesLoki4jAppenderToRoot() {
		initialize("dev", "loki");

		assertThat(rootLogger().getAppender("LOKI")).isInstanceOf(Loki4jAppender.class);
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
		return ((LoggerContext) LoggerFactory.getILoggerFactory()).getLogger(Logger.ROOT_LOGGER_NAME);
	}
}
