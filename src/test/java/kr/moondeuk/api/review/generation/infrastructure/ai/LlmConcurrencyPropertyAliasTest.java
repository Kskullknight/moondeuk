package kr.moondeuk.api.review.generation.infrastructure.ai;

import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;

import static org.assertj.core.api.Assertions.assertThat;

// app.ai.llm.max-concurrency 의 env 별칭(DEV-610) — 새 이름 LLM_MAX_CONCURRENCY 가 우선하고, 없으면 옛 BEDROCK_MAX_CONCURRENCY,
// 둘 다 없으면 8. 운영 application.properties(테스트 리소스가 클래스패스에서 가리므로 파일로 읽는다)의 실제 플레이스홀더 문자열을 그대로 풀어 본다.
class LlmConcurrencyPropertyAliasTest {

    private static String placeholder() throws IOException {
        Properties props = new Properties();
        try (InputStream in = Files.newInputStream(Path.of("src/main/resources/application.properties"))) {
            props.load(in);
        }
        String value = props.getProperty("app.ai.llm.max-concurrency");
        assertThat(value).as("application.properties 에 app.ai.llm.max-concurrency 가 있어야 한다").isNotNull();
        return value;
    }

    @Test
    void 새_env_가_있으면_그_값을_쓴다() throws IOException {
        MockEnvironment env = new MockEnvironment()
                .withProperty("LLM_MAX_CONCURRENCY", "16")
                .withProperty("BEDROCK_MAX_CONCURRENCY", "4");

        assertThat(env.resolveRequiredPlaceholders(placeholder())).isEqualTo("16");
    }

    @Test
    void 새_env_가_없으면_옛_BEDROCK_MAX_CONCURRENCY_로_기동한다() throws IOException {
        MockEnvironment env = new MockEnvironment().withProperty("BEDROCK_MAX_CONCURRENCY", "4");

        assertThat(env.resolveRequiredPlaceholders(placeholder())).isEqualTo("4");
    }

    @Test
    void 둘_다_없으면_기본_8_이다() throws IOException {
        assertThat(new MockEnvironment().resolveRequiredPlaceholders(placeholder())).isEqualTo("8");
    }
}
