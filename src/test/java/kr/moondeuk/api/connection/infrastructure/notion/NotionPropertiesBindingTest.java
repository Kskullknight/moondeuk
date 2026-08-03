package kr.moondeuk.api.connection.infrastructure.notion;

import kr.moondeuk.api.support.AbstractApiIntegrationTest;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.context.ConfigurationPropertiesAutoConfiguration;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;

import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * app.connection.notion.api-version 이 실제로 바인딩되는지 잠근다.
 *
 * <p>테스트용 application.properties가 main의 것을 통째로 대체하므로, 키 이름을 잘못 적어도
 * 기존 테스트는 전부 통과한다(코드 기본값으로 조용히 떨어진다). 여기서 키 이름과 기본값을 함께 확인한다.
 */
class NotionPropertiesBindingTest extends AbstractApiIntegrationTest {

    private static final String VALID_STATE_SECRET =
            "app.connection.notion.state-secret=state-secret-32bytes-minimum!!!!";

    @Autowired
    NotionProperties notionProperties;

    @Nested
    class 애플리케이션_컨텍스트 {

        @Test
        void 주입된_설정의_노션_API_버전은_현재_버전이다() {
            // when & then
            assertThat(notionProperties.apiVersion()).isEqualTo("2026-03-11");
        }
    }

    @Nested
    class 운영_설정_파일 {

        // 테스트용 application.properties가 main의 것을 통째로 대체하므로, 어떤 스프링 컨텍스트로도
        // main 설정 파일의 내용은 검증되지 않는다(키를 잘못 적어도 코드 기본값으로 조용히 떨어진다).
        // 그래서 파일을 직접 읽어 확인한다.
        private final Path mainProperties = Path.of("src/main/resources/application.properties");

        @Test
        void 노션_API_버전_키가_환경변수_롤백_레버와_함께_선언돼_있다() throws IOException {
            // given
            Properties properties = new Properties();
            try (Reader reader = Files.newBufferedReader(mainProperties, StandardCharsets.UTF_8)) {
                properties.load(reader);
            }

            // when
            String apiVersion = properties.getProperty("app.connection.notion.api-version");

            // then
            assertThat(apiVersion).isEqualTo("${NOTION_API_VERSION:2026-03-11}");
        }
    }

    @Nested
    class 프로퍼티_바인딩 {

        private final ApplicationContextRunner runner = new ApplicationContextRunner()
                .withConfiguration(org.springframework.boot.autoconfigure.AutoConfigurations
                        .of(ConfigurationPropertiesAutoConfiguration.class))
                .withUserConfiguration(NotionPropertiesConfig.class);

        @Test
        void 설정_키로_지정한_버전이_그대로_바인딩된다() {
            // given & when & then - NOTION_API_VERSION 환경변수 override가 타는 경로와 동일하다
            runner.withPropertyValues("app.connection.notion.api-version=2025-09-03", VALID_STATE_SECRET)
                    .run(context -> assertThat(context.getBean(NotionProperties.class).apiVersion())
                            .isEqualTo("2025-09-03"));
        }

        @Test
        void 설정_키가_없으면_코드_기본값인_현재_버전으로_떨어진다() {
            // when & then
            runner.withPropertyValues(VALID_STATE_SECRET)
                    .run(context -> assertThat(context.getBean(NotionProperties.class).apiVersion())
                            .isEqualTo("2026-03-11"));
        }
    }

    /**
     * state 서명키는 없으면 기동을 막아야 한다.
     *
     * <p>main 설정이 {@code ${NOTION_STATE_SECRET}} 로 선언돼 있는데, 스프링은 값을 못 찾은
     * 플레이스홀더를 예외 없이 <b>리터럴 문자열 그대로</b> 바인딩한다. 그래서 환경변수를 빠뜨려도
     * 앱이 정상 기동하고, 누구나 아는 문자열이 OAuth state 의 HMAC 키가 된다
     * (= state 위조 가능). 조용히 넘어가지 않도록 여기서 잠근다.
     */
    @Nested
    class 상태_서명키_검증 {

        private final ApplicationContextRunner runner = new ApplicationContextRunner()
                .withConfiguration(org.springframework.boot.autoconfigure.AutoConfigurations
                        .of(ConfigurationPropertiesAutoConfiguration.class))
                .withUserConfiguration(NotionPropertiesConfig.class);

        @Test
        void 미해결_플레이스홀더가_그대로_들어오면_기동에_실패한다() {
            // given & when & then - 환경변수를 주입하지 않은 운영 환경에서 실제로 바인딩되는 값
            runner.withPropertyValues("app.connection.notion.state-secret=${NOTION_STATE_SECRET}")
                    .run(context -> assertThat(context).hasFailed()
                            .getFailure()
                            .rootCause()
                            .hasMessageContaining("NOTION_STATE_SECRET"));
        }

        @Test
        void 설정_키가_아예_없으면_기동에_실패한다() {
            // when & then
            runner.run(context -> assertThat(context).hasFailed()
                    .getFailure()
                    .rootCause()
                    .hasMessageContaining("NOTION_STATE_SECRET"));
        }

        @Test
        void 빈_값이면_기동에_실패한다() {
            // when & then
            runner.withPropertyValues("app.connection.notion.state-secret=   ")
                    .run(context -> assertThat(context).hasFailed()
                            .getFailure()
                            .rootCause()
                            .hasMessageContaining("NOTION_STATE_SECRET"));
        }

        @Test
        void 실제_값이_주입되면_그대로_바인딩된다() {
            // when & then
            runner.withPropertyValues(VALID_STATE_SECRET)
                    .run(context -> assertThat(context.getBean(NotionProperties.class).stateSecret())
                            .isEqualTo("state-secret-32bytes-minimum!!!!"));
        }
    }

    @Configuration(proxyBeanMethods = false)
    @EnableConfigurationProperties(NotionProperties.class)
    static class NotionPropertiesConfig {
    }
}
