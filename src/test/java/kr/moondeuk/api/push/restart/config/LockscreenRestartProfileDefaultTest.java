package kr.moondeuk.api.push.restart.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.boot.env.PropertiesPropertySourceLoader;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.PropertySource;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.io.FileSystemResource;

/**
 * 잠금카드 재시작 푸시 켜짐 여부 — prod 프로필만 기본 켜짐, 환경변수가 항상 우선(긴급 끄기).
 *
 * <p>src/test/resources/application.properties 가 클래스패스에서 main 설정을 가리므로
 * main 설정 파일을 직접 읽어 Spring 과 같은 순서(환경변수 > 프로필 파일 > 기본 파일)로 겹친다.
 */
class LockscreenRestartProfileDefaultTest {

    private static final String KEY = "app.push.lockscreen-restart.enabled";
    private static final String MAIN = "src/main/resources/";

    @Test
    void prod_프로필이면_잠금카드_재시작이_기본으로_켜진다() throws IOException {
        assertThat(resolve(List.of("prod"), Map.of())).isEqualTo("true");
    }

    @Test
    void 기본_프로필이면_잠금카드_재시작이_꺼져_있다() throws IOException {
        assertThat(resolve(List.of(), Map.of())).isEqualTo("false");
        assertThat(resolve(List.of("dev"), Map.of())).isEqualTo("false");
    }

    @Test
    void prod_프로필이어도_환경변수가_false면_꺼진다() throws IOException {
        assertThat(resolve(List.of("prod"), Map.of("LOCKSCREEN_RESTART_ENABLED", "false")))
                .isEqualTo("false");
    }

    private static String resolve(List<String> profiles, Map<String, Object> env) throws IOException {
        StandardEnvironment environment = new StandardEnvironment();
        var sources = environment.getPropertySources();
        sources.remove(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME);
        sources.remove(StandardEnvironment.SYSTEM_PROPERTIES_PROPERTY_SOURCE_NAME);
        sources.addFirst(new MapPropertySource("env", env));
        for (String profile : profiles) {
            load("application-" + profile + ".properties").forEach(sources::addLast);
        }
        load("application.properties").forEach(sources::addLast);
        return environment.getProperty(KEY);
    }

    private static List<PropertySource<?>> load(String name) throws IOException {
        FileSystemResource file = new FileSystemResource(MAIN + name);
        if (!file.exists()) {
            return List.of();
        }
        return new PropertiesPropertySourceLoader().load(name, file);
    }
}
