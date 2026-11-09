package kr.moondeuk.api.review.generation.infrastructure.ai;

import kr.moondeuk.api.review.generation.infrastructure.ai.openai.OpenAiLlmClient;
import kr.moondeuk.api.review.generation.infrastructure.ai.openrouter.OpenRouterOpenAIClient;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

// 모든 LlmClient 호출은 모델 ID 를 넘기고, 라우터가 접두사 하나로 벤더를 정한다 (DEV-596)
class RoutingLlmClientTest {

    private final LlmClient bedrock = mock(LlmClient.class);
    private final OpenAiLlmClient openAi = mock(OpenAiLlmClient.class);
    private final OpenRouterOpenAIClient openRouter = mock(OpenRouterOpenAIClient.class);
    private final RoutingLlmClient router = new RoutingLlmClient(bedrock, openAi, openRouter);
    private final QuizSourceDocument source = QuizSourceDocument.withoutImages("s3://doc.docx");

    @Test
    void openai_접두사_모델은_모든_메서드가_OpenAI_클라이언트로_간다() {
        router.generateQuizCommands("openai:gpt-6-luna", source, "q");
        router.summarize("openai:gpt-6-luna", "s", "u", 100);
        router.generateQuizCommandsFromMarkdown("openai:gpt-6.1-sol", "md", "instr");
        router.rateSegments("openai:gpt-6.1-sol", "s", "u", 2);
        router.extractConcepts("openai:gpt-6.1-sol", "s", "u");
        router.transcribeDocument("openai:gpt-6-luna", "s3://doc", "s", "u", 100);
        router.generateFolderTitle("openai:gpt-6-luna", "s", "u");

        verify(openAi).generateQuizCommands("openai:gpt-6-luna", source, "q");
        verify(openAi).summarize("openai:gpt-6-luna", "s", "u", 100);
        verify(openAi).generateQuizCommandsFromMarkdown("openai:gpt-6.1-sol", "md", "instr");
        verify(openAi).rateSegments("openai:gpt-6.1-sol", "s", "u", 2);
        verify(openAi).extractConcepts("openai:gpt-6.1-sol", "s", "u");
        verify(openAi).transcribeDocument("openai:gpt-6-luna", "s3://doc", "s", "u", 100);
        verify(openAi).generateFolderTitle("openai:gpt-6-luna", "s", "u");
        verifyNoInteractions(bedrock);
    }

    @Test
    void 접두사가_없는_모델은_모든_메서드가_Bedrock으로_간다() {
        router.generateQuizCommands("us.anthropic.claude-sonnet-4-6", source, "q");
        router.summarize("us.amazon.nova-lite-v1:0", "s", "u", 100);
        router.generateQuizCommandsFromMarkdown("us.anthropic.claude-sonnet-4-6", "md", null);
        router.rateSegments("us.anthropic.claude-sonnet-4-6", "s", "u", 2);
        router.extractConcepts("openai.gpt-oss-120b-1:0", "s", "u");  // Bedrock 호스팅 OSS — 접두사 'openai:' 가 아니다
        router.transcribeDocument("us.amazon.nova-lite-v1:0", "s3://doc", "s", "u", 100);
        router.generateFolderTitle("us.anthropic.claude-haiku-4-5-20251001-v1:0", "s", "u");

        verify(bedrock).generateQuizCommands("us.anthropic.claude-sonnet-4-6", source, "q");
        verify(bedrock).summarize("us.amazon.nova-lite-v1:0", "s", "u", 100);
        verify(bedrock).generateQuizCommandsFromMarkdown("us.anthropic.claude-sonnet-4-6", "md", null);
        verify(bedrock).rateSegments("us.anthropic.claude-sonnet-4-6", "s", "u", 2);
        verify(bedrock).extractConcepts("openai.gpt-oss-120b-1:0", "s", "u");
        verify(bedrock).transcribeDocument("us.amazon.nova-lite-v1:0", "s3://doc", "s", "u", 100);
        verify(bedrock).generateFolderTitle("us.anthropic.claude-haiku-4-5-20251001-v1:0", "s", "u");
        verifyNoInteractions(openAi);
    }

    @Test
    void 모델이_null이거나_공백이면_숨은_기본값_없이_거부한다() {
        // 예전엔 null 이면 Bedrock 클라이언트가 자기 설정 모델로 채웠다 — 호출자가 모델을 빠뜨린 버그가 조용히 Bedrock 으로 갔다
        for (String missing : new String[]{null, "", "  "}) {
            List<Executable> calls = List.of(
                    () -> router.generateQuizCommands(missing, source, "q"),
                    () -> router.summarize(missing, "s", "u", 1),
                    () -> router.generateQuizCommandsFromMarkdown(missing, "md", null),
                    () -> router.rateSegments(missing, "s", "u", 1),
                    () -> router.extractConcepts(missing, "s", "u"),
                    () -> router.transcribeDocument(missing, "s3://doc", "s", "u", 1),
                    () -> router.generateFolderTitle(missing, "s", "u"));
            for (Executable call : calls) {
                assertThatThrownBy(call::execute).isInstanceOf(IllegalArgumentException.class);
            }
        }
        verifyNoInteractions(bedrock, openAi);
    }

    @Test
    void 접두사_판정은_정확히_openai_콜론으로만_한다() {
        router.summarize("OpenAI:gpt", "s", "u", 1);
        router.summarize("openai-gpt", "s", "u", 1);

        verify(bedrock).summarize("OpenAI:gpt", "s", "u", 1);
        verify(bedrock).summarize("openai-gpt", "s", "u", 1);
        verifyNoInteractions(openAi, openRouter);
    }

    // DEV-700 — openrouter: 접두사는 OpenRouter 클라이언트로. 모델 ID 의 나머지(openai/gpt-6-luna)에 슬래시가 있어도 접두사 판정에 영향 없다
    @Test
    void openrouter_접두사_모델은_모든_메서드가_OpenRouter_클라이언트로_간다() {
        // given
        String luna = "openrouter:openai/gpt-6-luna";

        // when
        router.generateQuizCommands(luna, source, "q");
        router.summarize(luna, "s", "u", 100);
        router.generateQuizCommandsFromMarkdown(luna, "md", "instr");
        router.rateSegments(luna, "s", "u", 2);
        router.extractConcepts(luna, "s", "u");
        router.transcribeDocument(luna, "s3://doc", "s", "u", 100);
        router.generateFolderTitle(luna, "s", "u");

        // then
        verify(openRouter).generateQuizCommands(luna, source, "q");
        verify(openRouter).summarize(luna, "s", "u", 100);
        verify(openRouter).generateQuizCommandsFromMarkdown(luna, "md", "instr");
        verify(openRouter).rateSegments(luna, "s", "u", 2);
        verify(openRouter).extractConcepts(luna, "s", "u");
        verify(openRouter).transcribeDocument(luna, "s3://doc", "s", "u", 100);
        verify(openRouter).generateFolderTitle(luna, "s", "u");
        verifyNoInteractions(bedrock, openAi);
    }

    @Test
    void openai_접두사는_OpenRouter_가_아니라_OpenAI_직접_호출로_남는다() {
        // given — 회전 판정·롤백 경로용 OpenAI 직접 호출은 이번 전환에서 그대로 둔다
        String direct = "openai:gpt-6-luna";

        // when
        router.summarize(direct, "s", "u", 1);

        // then
        verify(openAi).summarize(direct, "s", "u", 1);
        verifyNoInteractions(openRouter, bedrock);
    }
}
