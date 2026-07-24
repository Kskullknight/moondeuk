package kr.moondeuk.api.review.generation.infrastructure.ai.bedrock;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import kr.moondeuk.api.review.quiz.domain.QuizCommand;
import kr.moondeuk.api.review.quiz.exception.NoValidQuizException;
import kr.moondeuk.api.review.generation.exception.BedrockApiException;
import kr.moondeuk.api.review.generation.exception.QuizJsonParseException;
import kr.moondeuk.api.review.generation.infrastructure.S3.S3ContentReader;
import kr.moondeuk.api.review.generation.infrastructure.ai.LlmClient;
import kr.moondeuk.api.review.generation.infrastructure.ai.QuizPromptProvider;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import software.amazon.awssdk.awscore.exception.AwsServiceException;
import software.amazon.awssdk.core.SdkBytes;
import software.amazon.awssdk.core.exception.SdkClientException;
import software.amazon.awssdk.services.bedrockruntime.BedrockRuntimeClient;
import software.amazon.awssdk.services.bedrockruntime.model.ContentBlock;
import software.amazon.awssdk.services.bedrockruntime.model.ConversationRole;
import software.amazon.awssdk.services.bedrockruntime.model.ConverseResponse;
import software.amazon.awssdk.services.bedrockruntime.model.DocumentBlock;
import software.amazon.awssdk.services.bedrockruntime.model.DocumentFormat;
import software.amazon.awssdk.services.bedrockruntime.model.DocumentSource;
import software.amazon.awssdk.services.bedrockruntime.model.Message;
import software.amazon.awssdk.services.bedrockruntime.model.OutputFormatStructure;
import software.amazon.awssdk.services.bedrockruntime.model.OutputFormatType;
import software.amazon.awssdk.services.bedrockruntime.model.SystemContentBlock;

import java.util.List;
import java.util.Map;

@Slf4j
@Component("sdkBedrockLlmClient")
public class SdkBedrockLlmClient implements LlmClient {

    // Bedrock 네이티브 구조화 출력(constrained decoding)용 스키마. Claude 4.5 계열 이상에서만 지원된다.
    // s3Location 문서 참조는 Nova 전용이라 문서는 S3에서 바이트로 내려받아 첨부한다.
    // minItems/maxItems 등 배열 제약 키워드는 Bedrock 구조화 출력이 400으로 거부한다 —
    // 개수 제약은 프롬프트(정확히 4개·최대 15문제) + sanitize 후처리로 강제한다.
    static final String QUIZZES_SCHEMA = """
            {
              "type": "object",
              "properties": {
                "quizzes": {
                  "type": "array",
                  "items": {
                    "type": "object",
                    "properties": {
                      "question": {"type": "string", "description": "퀴즈 질문"},
                      "answer": {"type": "string", "description": "정답. choices 중 정확히 하나와 완전히 동일한 문자열"},
                      "choices": {
                        "type": "array",
                        "description": "객관식 보기 정확히 4개. 정확히 하나가 answer 와 동일해야 하며 나머지 3개는 서로 겹치지 않는 오답",
                        "items": {"type": "string"}
                      }
                    },
                    "required": ["question", "answer", "choices"],
                    "additionalProperties": false
                  }
                }
              },
              "required": ["quizzes"],
              "additionalProperties": false
            }
            """;

    private static final int MAX_QUIZ_COUNT = 15;
    private static final int CHOICE_COUNT = 4;

    private final BedrockRuntimeClient bedrockClient;
    private final QuizPromptProvider promptProvider;
    private final S3ContentReader s3ContentReader;
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final String modelId;
    private final int maxTokens;

    public SdkBedrockLlmClient(BedrockRuntimeClient bedrockClient,
                               QuizPromptProvider promptProvider,
                               S3ContentReader s3ContentReader,
                               @Value("${app.ai.bedrock.sdk.model-id}") String modelId,
                               @Value("${app.ai.bedrock.sdk.max-tokens}") int maxTokens) {
        this.bedrockClient = bedrockClient;
        this.promptProvider = promptProvider;
        this.s3ContentReader = s3ContentReader;
        this.modelId = modelId;
        this.maxTokens = maxTokens;
    }

    @Override
    public List<QuizCommand> generateQuizCommands(String documentUrl, String query) {
        byte[] documentBytes = s3ContentReader.download(documentUrl);

        Message message = Message.builder()
                .role(ConversationRole.USER)
                .content(
                        ContentBlock.fromDocument(DocumentBlock.builder()
                                .format(inferFormat(documentUrl))
                                .name("study-material")
                                .source(DocumentSource.fromBytes(SdkBytes.fromByteArray(documentBytes)))
                                .build()),
                        ContentBlock.fromText(promptProvider.userPrompt(query)))
                .build();

        ConverseResponse response;
        try {
            response = bedrockClient.converse(request -> request
                    .modelId(modelId)
                    .system(SystemContentBlock.fromText(promptProvider.systemPrompt()))
                    .messages(message)
                    .outputConfig(output -> output.textFormat(format -> format
                            .type(OutputFormatType.JSON_SCHEMA)
                            .structure(OutputFormatStructure.fromJsonSchema(schema -> schema
                                    .name("quizzes")
                                    .description("생성된 퀴즈 목록")
                                    .schema(QUIZZES_SCHEMA)))))
                    .inferenceConfig(config -> config.maxTokens(maxTokens)));
        } catch (AwsServiceException e) {
            // 에러코드는 도메인 예외 메시지에 담아 잡 상태 API까지 전달하고, AWS 상세 메시지는 로그로만 남긴다.
            String errorCode = e.awsErrorDetails() != null && e.awsErrorDetails().errorCode() != null
                    ? e.awsErrorDetails().errorCode() : "UNKNOWN";
            String awsMessage = e.awsErrorDetails() != null
                    ? e.awsErrorDetails().errorMessage() : e.getMessage();
            log.error("Bedrock 호출 실패 [{} / HTTP {}]: {}", errorCode, e.statusCode(), awsMessage, e);
            throw new BedrockApiException(errorCode, e.statusCode(), e);
        } catch (SdkClientException e) {
            log.error("Bedrock 연결 실패: {}", e.getMessage(), e);
            throw new BedrockApiException(e);
        }

        return extractQuizCommands(response);
    }

    // 확장자로 문서 포맷을 추론한다 (쿼리스트링 무시). 모르면 기존 동작대로 PDF.
    private static DocumentFormat inferFormat(String documentUrl) {
        String path = documentUrl.split("[?#]")[0].toLowerCase();
        if (path.endsWith(".md")) {
            return DocumentFormat.MD;
        }
        if (path.endsWith(".txt")) {
            return DocumentFormat.TXT;
        }
        return DocumentFormat.PDF;
    }

    private List<QuizCommand> extractQuizCommands(ConverseResponse response) {
        String stopReason = response.stopReasonAsString();
        String json = response.output().message().content().stream()
                .map(ContentBlock::text)
                .filter(text -> text != null && !text.isBlank())
                .findFirst()
                .orElse(null);
        if (json == null) {
            log.error("LLM 응답에 텍스트가 없습니다 [중단 사유: {}]", stopReason);
            throw new NoValidQuizException();
        }

        List<QuizCommand> quizzes;
        try {
            Map<String, Object> parsed = objectMapper.readValue(json, new TypeReference<>() {});
            quizzes = objectMapper.convertValue(
                    parsed.get("quizzes"), new TypeReference<List<QuizCommand>>() {});
        } catch (Exception e) {
            // raw 응답은 클라이언트에 노출하지 않고 로그로만 — 원인 추적용으로 앞부분만 남긴다.
            log.error("LLM 응답 파싱 실패 [중단 사유: {}]: {}", stopReason, truncate(json, 500), e);
            throw new QuizJsonParseException(stopReason, e);
        }
        return sanitize(quizzes);
    }

    private static String truncate(String text, int maxLength) {
        return text.length() <= maxLength ? text : text.substring(0, maxLength) + "…(절단)";
    }

    // 스키마가 개수를 강제하지 못하므로 여기서 정제한다 — 불량 문항은 드롭, 상한 초과는 절단.
    // 정제 후 남은 문항은 서비스단 requireValidChoices 불변식(전 문항 유효)을 통과한다.
    static List<QuizCommand> sanitize(List<QuizCommand> quizzes) {
        if (quizzes == null) {
            throw new NoValidQuizException();
        }
        List<QuizCommand> valid = quizzes.stream()
                .filter(QuizCommand::isValid)
                .filter(quiz -> quiz.choices().size() == CHOICE_COUNT && quiz.hasValidChoices())
                .limit(MAX_QUIZ_COUNT)
                .toList();
        if (valid.isEmpty()) {
            throw new NoValidQuizException();
        }
        return valid;
    }
}
