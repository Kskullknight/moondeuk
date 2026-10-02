package kr.moondeuk.api.review.generation.application;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import kr.moondeuk.api.review.generation.domain.FolderNamingPolicy;
import kr.moondeuk.api.review.generation.infrastructure.ai.BedrockConcurrencyLimiter;
import kr.moondeuk.api.review.generation.infrastructure.ai.FolderTitlePromptProvider;
import kr.moondeuk.api.review.quiz.domain.QuizCommand;
import kr.moondeuk.api.support.FakeLlmClient;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;

import java.util.List;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;

// DEV-567 — 생성 완료 후 퀴즈 내용으로 폴더 제목을 만든다. 실패·빈 응답·비활성은 모두 기존 이름 유지(폴백).
class FolderTitleGeneratorTest {

    SimpleMeterRegistry meterRegistry = new SimpleMeterRegistry();
    FakeLlmClient llmClient = new FakeLlmClient();

    FolderTitleGenerator generatorWith(boolean enabled, int maxLength) {
        FolderTitlePromptProvider prompts = new FolderTitlePromptProvider(
                new ClassPathResource("prompts/folder-title-system.st"),
                new ClassPathResource("prompts/folder-title-user.st"));
        FolderNamingPolicy namingPolicy = new FolderNamingPolicy(maxLength, "제목 없음");
        return new FolderTitleGenerator(llmClient, prompts, namingPolicy,
                new BedrockConcurrencyLimiter(8), meterRegistry, enabled,
                new GenerationModels("gen-model", "title-model"));
    }

    private static QuizCommand quiz(String question) {
        return new QuizCommand(question, "답", List.of("답", "오답1", "오답2", "오답3"));
    }

    @Test
    void 퀴즈_질문들로_제목을_생성한다() {
        llmClient.folderTitle = "운영체제 프로세스 스케줄링";
        FolderTitleGenerator generator = generatorWith(true, 255);

        String title = generator.generate("IMG_1234",
                List.of(quiz("라운드 로빈이란?"), quiz("선점형 스케줄링이란?")));

        assertThat(title).isEqualTo("운영체제 프로세스 스케줄링");
        assertThat(llmClient.lastFolderTitleModelId).isEqualTo("title-model");
        assertThat(llmClient.lastFolderTitleUserPrompt)
                .contains("라운드 로빈이란?")
                .contains("선점형 스케줄링이란?");
        assertThat(meterRegistry.counter("quiz.generation.folder_title", "result", "generated").count())
                .isEqualTo(1.0);
    }

    @Test
    void 제목이_상한을_넘으면_이름_정책대로_자른다() {
        llmClient.folderTitle = "아주 길게 생성된 폴더 제목입니다";
        FolderTitleGenerator generator = generatorWith(true, 5);

        assertThat(generator.generate("원래 이름", List.of(quiz("질문?")))).isEqualTo("아주 길게");
    }

    @Test
    void 빈_제목이_오면_기존_이름을_유지한다() {
        llmClient.folderTitle = "   ";
        FolderTitleGenerator generator = generatorWith(true, 255);

        assertThat(generator.generate("09/27 사진 6장 문제집", List.of(quiz("질문?"))))
                .isEqualTo("09/27 사진 6장 문제집");
    }

    @Test
    void 호출이_실패하면_기존_이름을_유지한다() {
        llmClient.error = new RuntimeException("Bedrock 호출 실패");
        FolderTitleGenerator generator = generatorWith(true, 255);

        assertThat(generator.generate("09/27 사진 6장 문제집", List.of(quiz("질문?"))))
                .isEqualTo("09/27 사진 6장 문제집");
        assertThat(meterRegistry.counter("quiz.generation.folder_title", "result", "fallback").count())
                .isEqualTo(1.0);
    }

    @Test
    void 비활성화면_호출_없이_기존_이름을_유지한다() {
        llmClient.folderTitle = "생성된 제목";
        FolderTitleGenerator generator = generatorWith(false, 255);

        assertThat(generator.generate("원래 이름", List.of(quiz("질문?")))).isEqualTo("원래 이름");
        assertThat(llmClient.lastFolderTitleUserPrompt).isNull();
    }

    @Test
    void 질문이_상한을_넘으면_앞쪽_일부만_프롬프트에_싣는다() {
        llmClient.folderTitle = "제목";
        FolderTitleGenerator generator = generatorWith(true, 255);
        List<QuizCommand> many = IntStream.rangeClosed(1, 35)
                .mapToObj(i -> quiz("질문-" + i)).toList();

        generator.generate("원래 이름", many);

        assertThat(llmClient.lastFolderTitleUserPrompt)
                .contains("질문-30")
                .doesNotContain("질문-31");
    }
}
