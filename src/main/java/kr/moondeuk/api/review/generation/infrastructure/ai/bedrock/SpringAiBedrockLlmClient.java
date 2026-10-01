package kr.moondeuk.api.review.generation.infrastructure.ai.bedrock;

import kr.moondeuk.api.review.generation.exception.S3DownloadException;
import kr.moondeuk.api.review.quiz.domain.QuizCommand;
import kr.moondeuk.api.review.generation.infrastructure.ai.LlmClient;
import kr.moondeuk.api.review.generation.infrastructure.ai.QuizPromptProvider;
import kr.moondeuk.api.review.generation.infrastructure.ai.QuizSourceDocument;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.content.Media;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.stereotype.Component;
import software.amazon.awssdk.services.s3.S3Uri;
import software.amazon.awssdk.services.s3.S3Utilities;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;
import software.amazon.awssdk.services.s3.presigner.model.GetObjectPresignRequest;

import java.net.URI;
import java.net.URISyntaxException;
import java.time.Duration;
import java.util.List;

@Component("springAiBedrockLlmClient")
public class SpringAiBedrockLlmClient implements LlmClient {

    @Override
    public String summarize(String modelId, String systemPrompt, String userPrompt, int maxOutputTokens) {
        throw new UnsupportedOperationException("적층 실험(DEV-415)은 sdkBedrockLlmClient 전용입니다");
    }

    @Override
    public List<QuizCommand> generateQuizCommandsFromMarkdown(String markdown) {
        throw new UnsupportedOperationException("적층 실험(DEV-415)은 sdkBedrockLlmClient 전용입니다");
    }

    @Override
    public List<QuizCommand> generateQuizCommandsFromMarkdown(String markdown, String keywordInstruction) {
        throw new UnsupportedOperationException("적층 실험(DEV-415)은 sdkBedrockLlmClient 전용입니다");
    }

    @Override
    public List<QuizCommand> generateQuizCommandsFromMarkdown(String generationModelId, String markdown,
                                                              String keywordInstruction) {
        throw new UnsupportedOperationException("적층 실험(DEV-415)은 sdkBedrockLlmClient 전용입니다");
    }

    @Override
    public List<kr.moondeuk.api.review.generation.application.dto.SegmentImportance> rateSegments(
            String generationModelId, String systemPrompt, String userPrompt, int segmentCount) {
        throw new UnsupportedOperationException("적층 실험(DEV-415)은 sdkBedrockLlmClient 전용입니다");
    }

    @Override
    public kr.moondeuk.api.review.generation.application.dto.ConceptExtraction extractConcepts(
            String generationModelId, String systemPrompt, String userPrompt) {
        throw new UnsupportedOperationException("클러스터 실험(DEV-417)은 sdkBedrockLlmClient 전용입니다");
    }

    @Override
    public String transcribeDocument(String modelId, String documentUrl, String systemPrompt, String userPrompt,
                                     int maxOutputTokens) {
        throw new UnsupportedOperationException("PDF 텍스트 변환은 SDK 클라이언트만 지원한다");
    }

    @Override
    public String generateFolderTitle(String modelId, String systemPrompt, String userPrompt) {
        throw new UnsupportedOperationException("폴더 제목 생성(DEV-567)은 SDK 클라이언트만 지원한다");
    }

    private static final Duration PRESIGN_DURATION = Duration.ofMinutes(10);

    private final ChatClient chatClient;
    private final QuizPromptProvider promptProvider;
    private final S3Presigner s3Presigner;
    private final S3Utilities s3Utilities;

    public SpringAiBedrockLlmClient(ChatClient.Builder chatClientBuilder,
                                    QuizPromptProvider promptProvider,
                                    S3Presigner s3Presigner,
                                    S3Utilities s3Utilities) {
        this.chatClient = chatClientBuilder.build();
        this.promptProvider = promptProvider;
        this.s3Presigner = s3Presigner;
        this.s3Utilities = s3Utilities;
    }

    // 미사용 대체 구현(컴파일 대상) — 이미지 첨부는 지원하지 않는다. 사용 클라이언트는 SdkBedrockLlmClient.
    @Override
    public List<QuizCommand> generateQuizCommands(QuizSourceDocument source, String query) {
        URI presignedUrl = presign(source.documentUrl());

        return chatClient.prompt()
                .system(promptProvider.systemPrompt())
                .user(user -> user
                        .text(promptProvider.userPrompt(query))
                        .media(Media.builder()
                                .mimeType(Media.Format.DOC_PDF)
                                .data(presignedUrl)
                                .name("study-material")
                                .build()))
                .call()
                .entity(new ParameterizedTypeReference<List<QuizCommand>>() {});
    }

    private URI presign(String documentUrl) {
        S3Uri s3Uri = s3Utilities.parseUri(URI.create(documentUrl));

        String bucket = s3Uri.bucket()
                .orElseThrow(() -> new S3DownloadException(
                        new IllegalArgumentException("버킷을 찾을 수 없는 URL: " + documentUrl)
                ));
        String key = s3Uri.key()
                .orElseThrow(() -> new S3DownloadException(
                        new IllegalArgumentException("키를 찾을 수 없는 URL: " + documentUrl)
                ));

        GetObjectPresignRequest request = GetObjectPresignRequest.builder()
                .signatureDuration(PRESIGN_DURATION)
                .getObjectRequest(get -> get.bucket(bucket).key(key))
                .build();

        try {
            return s3Presigner.presignGetObject(request).url().toURI();
        } catch (URISyntaxException e) {
            throw new S3DownloadException(e);
        }
    }
}
