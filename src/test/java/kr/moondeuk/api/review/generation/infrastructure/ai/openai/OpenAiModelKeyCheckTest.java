package kr.moondeuk.api.review.generation.infrastructure.ai.openai;

import org.junit.jupiter.api.Test;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

// 운영 생성 경로 모델이 openai: 인데 키가 비면 기동을 거부한다 — 배포 뒤 사용자 잡이 전부 UNKNOWN 으로 실패하는 대신
// ECS 헬스체크가 롤아웃을 막도록 (DEV-590)
class OpenAiModelKeyCheckTest {

    private static final String HAIKU = "us.anthropic.claude-haiku-4-5-20251001-v1:0";

    private static OpenAiProperties properties(String apiKey) {
        return new OpenAiProperties(apiKey, null, Duration.ofSeconds(10), Duration.ofMinutes(3), 16384, "low", null);
    }

    @Test
    void 생성_모델이_openai_인데_키가_비면_기동을_거부한다() {
        assertThatThrownBy(() -> new OpenAiModelKeyCheck(properties(""), "openai:gpt-6-luna", "us.anthropic.claude-haiku-4-5-20251001-v1:0", HAIKU, true))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("CLUSTER_GENERATION_MODEL_ID")
                .hasMessageContaining("OPENAI_API_KEY");
    }

    @Test
    void 변환_모델이_openai_인데_키가_비면_기동을_거부한다() {
        assertThatThrownBy(() -> new OpenAiModelKeyCheck(properties(null), "us.anthropic.claude-sonnet-4-6", "openai:gpt-6-luna", HAIKU, true))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("PDF_TRANSCRIBE_MODEL_ID");
    }

    @Test
    void 못_찾은_플레이스홀더가_리터럴로_바인딩된_키도_미설정으로_본다() {
        assertThatThrownBy(() -> new OpenAiModelKeyCheck(properties("${OPENAI_API_KEY}"), "openai:gpt-6-luna", "openai:gpt-6-luna", HAIKU, true))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void 키가_있으면_openai_모델로_기동한다() {
        assertThatCode(() -> new OpenAiModelKeyCheck(properties("sk-test"), "openai:gpt-6-luna", "openai:gpt-6-luna", HAIKU, true))
                .doesNotThrowAnyException();
    }

    @Test
    void openai_모델을_쓰지_않으면_키가_없어도_기동한다() {
        // 로컬·테스트는 키 없이 Bedrock 모델로 뜬다 — 워크벤치 드롭다운의 openai: 선택은 호출 시점에만 거부된다
        assertThatCode(() -> new OpenAiModelKeyCheck(properties(""), "us.anthropic.claude-sonnet-4-6", "us.anthropic.claude-haiku-4-5-20251001-v1:0", HAIKU, true))
                .doesNotThrowAnyException();
    }

    @Test
    void 폴더_제목_모델이_openai_인데_키가_비면_기동을_거부한다() {
        // DEV-596 — 폴더 제목도 라우터 경유로 OpenAI 에 갈 수 있다
        assertThatThrownBy(() -> new OpenAiModelKeyCheck(properties(""), HAIKU, HAIKU, "openai:gpt-6-luna", true))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("FOLDER_TITLE_MODEL_ID");
    }

    @Test
    void 폴더_제목이_꺼져_있으면_제목_모델은_검사하지_않는다() {
        assertThatCode(() -> new OpenAiModelKeyCheck(properties(""), HAIKU, HAIKU, "openai:gpt-6-luna", false))
                .doesNotThrowAnyException();
    }
}
