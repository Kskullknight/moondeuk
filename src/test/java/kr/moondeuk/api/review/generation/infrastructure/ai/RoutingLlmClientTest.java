package kr.moondeuk.api.review.generation.infrastructure.ai;

import kr.moondeuk.api.review.generation.infrastructure.ai.openai.OpenAiLlmClient;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;

class RoutingLlmClientTest {

    private final LlmClient bedrock = mock(LlmClient.class);
    private final OpenAiLlmClient openAi = mock(OpenAiLlmClient.class);
    private final RoutingLlmClient router = new RoutingLlmClient(bedrock, openAi);

    @Test
    void openai_접두사_모델은_OpenAI_클라이언트로_간다() {
        router.summarize("openai:gpt-6-luna", "s", "u", 100);
        router.generateQuizCommandsFromMarkdown("openai:gpt-6.1-sol", "md", "instr");
        router.rateSegments("openai:gpt-6.1-sol", "s", "u", 2);
        router.extractConcepts("openai:gpt-6.1-sol", "s", "u");
        router.transcribeDocument("openai:gpt-6-luna", "s3://doc", "s", "u", 100);
        router.generateFolderTitle("openai:gpt-6-luna", "s", "u");

        verify(openAi).transcribeDocument("openai:gpt-6-luna", "s3://doc", "s", "u", 100);
        verify(openAi).generateFolderTitle("openai:gpt-6-luna", "s", "u");
        verify(openAi).summarize("openai:gpt-6-luna", "s", "u", 100);
        verify(openAi).generateQuizCommandsFromMarkdown("openai:gpt-6.1-sol", "md", "instr");
        verify(openAi).rateSegments("openai:gpt-6.1-sol", "s", "u", 2);
        verify(openAi).extractConcepts("openai:gpt-6.1-sol", "s", "u");
        verifyNoInteractions(bedrock);
    }

    @Test
    void 접두사가_없거나_null이면_Bedrock으로_간다() {
        router.summarize("us.amazon.nova-lite-v1:0", "s", "u", 100);
        router.generateQuizCommandsFromMarkdown(null, "md", null);
        router.rateSegments(null, "s", "u", 2);
        router.extractConcepts("openai.gpt-oss-120b-1:0", "s", "u");  // Bedrock 호스팅 OSS — 접두사 'openai:' 가 아니다
        router.transcribeDocument("us.amazon.nova-lite-v1:0", "s3://doc", "s", "u", 100);
        router.generateFolderTitle("us.anthropic.claude-haiku-4-5-20251001-v1:0", "s", "u");

        verify(bedrock).generateFolderTitle("us.anthropic.claude-haiku-4-5-20251001-v1:0", "s", "u");
        verify(bedrock).summarize("us.amazon.nova-lite-v1:0", "s", "u", 100);
        verify(bedrock).generateQuizCommandsFromMarkdown(null, "md", null);
        verify(bedrock).rateSegments(null, "s", "u", 2);
        verify(bedrock).extractConcepts("openai.gpt-oss-120b-1:0", "s", "u");
        verify(bedrock).transcribeDocument("us.amazon.nova-lite-v1:0", "s3://doc", "s", "u", 100);
        verifyNoInteractions(openAi);
    }

    @Test
    void 모델_인자가_없는_프로덕션_메서드는_항상_Bedrock이다() {
        QuizSourceDocument source = mock(QuizSourceDocument.class);
        router.generateQuizCommands(source, "q");
        router.generateQuizCommandsFromMarkdown("md");
        router.generateQuizCommandsFromMarkdown("md", "instr");

        verify(bedrock).generateQuizCommands(source, "q");
        verify(bedrock).generateQuizCommandsFromMarkdown("md");
        verify(bedrock).generateQuizCommandsFromMarkdown("md", "instr");
        verifyNoMoreInteractions(bedrock);
        verifyNoInteractions(openAi);
    }

    @Test
    void 접두사_판정은_정확히_openai_콜론으로만_한다() {
        router.summarize("OpenAI:gpt", "s", "u", 1);
        router.summarize("openai-gpt", "s", "u", 1);

        verify(bedrock).summarize("OpenAI:gpt", "s", "u", 1);
        verify(bedrock).summarize("openai-gpt", "s", "u", 1);
        verifyNoInteractions(openAi);
        verify(openAi, org.mockito.Mockito.never()).summarize(anyString(), anyString(), anyString(), anyInt());
        verify(openAi, org.mockito.Mockito.never()).generateQuizCommands(any(), any());
        List.of(); // 사용 안 함 경고 회피
    }
}
