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
            runner.withPropertyValues("app.connection.notion.api-version=2025-09-03")
                    .run(context -> assertThat(context.getBean(NotionProperties.class).apiVersion())
                            .isEqualTo("2025-09-03"));
        }

        @Test
        void 설정_키가_없으면_코드_기본값인_현재_버전으로_떨어진다() {
            // when & then
            runner.run(context -> assertThat(context.getBean(NotionProperties.class).apiVersion())
                    .isEqualTo("2026-03-11"));
        }
    }

    @Configuration(proxyBeanMethods = false)
    @EnableConfigurationProperties(NotionProperties.class)
    static class NotionPropertiesConfig {
    }
}
