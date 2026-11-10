package kr.moondeuk.api.review.generation.infrastructure.ai.openrouter;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

// 운영 생성 경로 모델이 openrouter: 인데 키가 비면 기동을 거부한다 — OpenAiModelKeyCheck(DEV-590)와 같은 규칙 (DEV-700).
// 배포 뒤 모든 잡이 실패하는 대신 ECS 헬스체크가 롤아웃을 막게 한다.
class OpenRouterModelKeyCheckTest {

    private static final String HAIKU = "us.anthropic.claude-haiku-4-5-20251001-v1:0";
    private static final String LUNA = "openrouter:openai/gpt-6-luna";

    private static OpenRouterProperties properties(String apiKey) {
        return new OpenRouterProperties(apiKey, null, null, null, null, null, null, null, null, null);
    }

    @Test
    void 생성_모델이_openrouter_인데_키가_비면_기동을_거부한다() {
        // when & then
        assertThatThrownBy(() -> new OpenRouterModelKeyCheck(properties(""), LUNA, HAIKU, HAIKU, true))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("CLUSTER_GENERATION_MODEL_ID")
                .hasMessageContaining("OPENROUTER_API_KEY");
    }

    @Test
    void 변환_모델이_openrouter_인데_키가_비면_기동을_거부한다() {
        // when & then
        assertThatThrownBy(() -> new OpenRouterModelKeyCheck(properties(null), HAIKU, LUNA, HAIKU, true))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("PDF_TRANSCRIBE_MODEL_ID");
    }

    @Test
    void 폴더_제목_모델이_openrouter_인데_키가_비면_기동을_거부한다() {
        // when & then
        assertThatThrownBy(() -> new OpenRouterModelKeyCheck(properties(""), HAIKU, HAIKU, LUNA, true))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("FOLDER_TITLE_MODEL_ID");
    }

    @Test
    void 폴더_제목이_꺼져_있으면_제목_모델은_검사하지_않는다() {
        // when & then
        assertThatCode(() -> new OpenRouterModelKeyCheck(properties(""), HAIKU, HAIKU, LUNA, false))
                .doesNotThrowAnyException();
    }

    @Test
    void 못_찾은_플레이스홀더가_리터럴로_바인딩된_키도_미설정으로_본다() {
        // when & then
        assertThatThrownBy(() -> new OpenRouterModelKeyCheck(properties("${OPENROUTER_API_KEY}"), LUNA, LUNA, HAIKU, true))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void 키가_있으면_openrouter_모델로_기동한다() {
        // when & then
        assertThatCode(() -> new OpenRouterModelKeyCheck(properties("sk-or-test"), LUNA, LUNA, LUNA, true))
                .doesNotThrowAnyException();
    }

    @Test
    void openai_직접_모델은_이_검사의_대상이_아니다() {
        // given — openai: 는 OpenAiModelKeyCheck 가 OPENAI_API_KEY 로 따로 본다
        String openAiDirect = "openai:gpt-6-luna";

        // when & then
        assertThatCode(() -> new OpenRouterModelKeyCheck(properties(""), openAiDirect, openAiDirect, HAIKU, true))
                .doesNotThrowAnyException();
    }

    @Test
    void openrouter_모델을_쓰지_않으면_키가_없어도_기동한다() {
        // when & then — 로컬·테스트는 키 없이 Bedrock 모델로 뜬다
        assertThatCode(() -> new OpenRouterModelKeyCheck(properties(""), "us.anthropic.claude-sonnet-4-6", HAIKU, HAIKU, true))
                .doesNotThrowAnyException();
    }
}
