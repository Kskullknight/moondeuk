package kr.moondeuk.api.review.generation.infrastructure.ai.bedrock;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.api.trace.Tracer;
import io.opentelemetry.context.Scope;
import kr.moondeuk.api.review.quiz.domain.QuizCommand;
import kr.moondeuk.api.review.quiz.exception.NoValidQuizException;
import kr.moondeuk.api.review.generation.exception.BedrockApiException;
import kr.moondeuk.api.review.generation.exception.EmptyQuizSourceException;
import kr.moondeuk.api.review.generation.exception.QuizJsonParseException;
import kr.moondeuk.api.review.generation.domain.McqPremisePolicy;
import kr.moondeuk.api.review.generation.infrastructure.S3.S3ContentReader;
import kr.moondeuk.api.review.generation.infrastructure.ai.LlmClient;
import kr.moondeuk.api.review.generation.infrastructure.ai.QuizPromptProvider;
import lombok.extern.slf4j.Slf4j;
import org.slf4j.MDC;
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

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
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
                      "question": {"type": "string", "description": "보기 없이 단답형으로 답할 수 있는 질문. '다음 중', '옳은 것은', '고르시오' 같은 보기 의존형·전제형 표현 금지"},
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
    private final Tracer tracer;
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final String modelId;
    private final int maxTokens;
    private final boolean captureContent;

    public SdkBedrockLlmClient(BedrockRuntimeClient bedrockClient,
                               QuizPromptProvider promptProvider,
                               S3ContentReader s3ContentReader,
                               Tracer tracer,
                               @Value("${app.ai.bedrock.sdk.model-id}") String modelId,
                               @Value("${app.ai.bedrock.sdk.max-tokens}") int maxTokens,
                               @Value("${app.observability.genai.capture-content}") boolean captureContent) {
        this.bedrockClient = bedrockClient;
        this.promptProvider = promptProvider;
        this.s3ContentReader = s3ContentReader;
        this.tracer = tracer;
        this.modelId = modelId;
        this.maxTokens = maxTokens;
        this.captureContent = captureContent;
    }

    @Override
    public List<QuizCommand> generateQuizCommands(String documentUrl, String query) {
        Span span = tracer.spanBuilder("chat " + modelId).startSpan();
        try (Scope ignored = span.makeCurrent()) {
            span.setAttribute("gen_ai.system", "aws.bedrock");
            // LangSmith 가격표의 Bedrock 항목은 provider가 amazon_bedrock으로 등록되어 있어
            // semconv 값(aws.bedrock) 그대로는 비용 계산에서 제외된다 — 매칭용 provider를 명시한다.
            span.setAttribute("langsmith.metadata.ls_provider", "amazon_bedrock");
            span.setAttribute("gen_ai.operation.name", "chat");
            span.setAttribute("gen_ai.request.model", modelId);
            span.setAttribute("gen_ai.request.max_tokens", maxTokens);
            // Brave(MDC) traceId를 실어 Loki 로그와 LangSmith 런을 교차 추적한다.
            String appTraceId = MDC.get("traceId");
            if (appTraceId != null) {
                span.setAttribute("langsmith.metadata.app_trace_id", appTraceId);
            }
            return doGenerate(documentUrl, query, span);
        } catch (RuntimeException e) {
            span.recordException(e);
            span.setStatus(StatusCode.ERROR);
            span.setAttribute("error.type", e.getClass().getSimpleName());
            if (e.getCause() instanceof AwsServiceException aws) {
                span.setAttribute("langsmith.metadata.aws_error_code", awsErrorCode(aws));
                span.setAttribute("langsmith.metadata.http_status", aws.statusCode());
            }
            throw e;
        } finally {
            span.end();
        }
    }

    private static String awsErrorCode(AwsServiceException e) {
        return e.awsErrorDetails() != null && e.awsErrorDetails().errorCode() != null
                ? e.awsErrorDetails().errorCode() : "UNKNOWN";
    }

    private List<QuizCommand> doGenerate(String documentUrl, String query, Span span) {
        // 프리사인 URL 쿼리스트링에는 서명 자격증명이 있으므로 URL 전체가 아닌 파일 이름만 남긴다.
        span.setAttribute("langsmith.metadata.document_name", extractFileName(documentUrl));
        span.setAttribute("langsmith.metadata.document_format", inferFormat(documentUrl).toString());

        long downloadStart = System.nanoTime();
        byte[] documentBytes = s3ContentReader.download(documentUrl);
        span.setAttribute("langsmith.metadata.download_ms", elapsedMs(downloadStart));
        span.setAttribute("langsmith.metadata.document_size_bytes", documentBytes.length);
        // 빈 문서를 그대로 보내면 Bedrock ValidationException(비실용적 메시지)으로 실패한다.
        // 업로드 시점 검증을 통과한 기존 0바이트 객체·S3 변조에 대한 최종 방어선.
        requireNonEmptyDocument(documentBytes, inferFormat(documentUrl));

        String systemPrompt = promptProvider.systemPrompt();
        String userPrompt = promptProvider.userPrompt(query);
        if (captureContent) {
            span.setAttribute("gen_ai.prompt", systemPrompt + "\n\n" + userPrompt);
        }

        Message message = Message.builder()
                .role(ConversationRole.USER)
                .content(
                        ContentBlock.fromDocument(DocumentBlock.builder()
                                .format(inferFormat(documentUrl))
                                .name("study-material")
                                .source(DocumentSource.fromBytes(SdkBytes.fromByteArray(documentBytes)))
                                .build()),
                        ContentBlock.fromText(userPrompt))
                .build();

        ConverseResponse response;
        long converseStart = System.nanoTime();
        try {
            response = bedrockClient.converse(request -> request
                    .modelId(modelId)
                    .system(SystemContentBlock.fromText(systemPrompt))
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
            String errorCode = awsErrorCode(e);
            String awsMessage = e.awsErrorDetails() != null
                    ? e.awsErrorDetails().errorMessage() : e.getMessage();
            log.error("Bedrock 호출 실패 [{} / HTTP {}]: {}", errorCode, e.statusCode(), awsMessage, e);
            throw new BedrockApiException(errorCode, e.statusCode(), e);
        } catch (SdkClientException e) {
            log.error("Bedrock 연결 실패: {}", e.getMessage(), e);
            throw new BedrockApiException(e);
        }

        span.setAttribute("langsmith.metadata.bedrock_ms", elapsedMs(converseStart));
        tagUsage(span, response);
        return extractQuizCommands(response, span);
    }

    private static long elapsedMs(long startNanos) {
        return (System.nanoTime() - startNanos) / 1_000_000;
    }

    private void tagUsage(Span span, ConverseResponse response) {
        if (response.usage() != null) {
            span.setAttribute("gen_ai.usage.input_tokens", response.usage().inputTokens());
            span.setAttribute("gen_ai.usage.output_tokens", response.usage().outputTokens());
            span.setAttribute("gen_ai.usage.total_tokens", response.usage().totalTokens());
            // 트레이싱 비활성 환경에서도 토큰 사용량은 로그로 집계할 수 있게 남긴다 (DEV-260).
            log.info("Bedrock 토큰 사용량 [model={}]: input={}, output={}, total={}", modelId,
                    response.usage().inputTokens(), response.usage().outputTokens(), response.usage().totalTokens());
        }
        span.setAttribute("gen_ai.response.finish_reasons", response.stopReasonAsString());
    }

    private static String extractFileName(String documentUrl) {
        String path = documentUrl.split("[?#]")[0];
        String lastSegment = path.substring(path.lastIndexOf('/') + 1);
        return URLDecoder.decode(lastSegment, StandardCharsets.UTF_8);
    }

    // 텍스트 포맷(MD·TXT)은 공백뿐인 내용도 빈 문서로 취급하고, 바이너리(PDF)는 길이만 검사한다.
    private static void requireNonEmptyDocument(byte[] documentBytes, DocumentFormat format) {
        boolean textFormat = format == DocumentFormat.MD || format == DocumentFormat.TXT;
        boolean empty = textFormat
                ? new String(documentBytes, StandardCharsets.UTF_8).isBlank()
                : documentBytes.length == 0;
        if (empty) {
            throw new EmptyQuizSourceException();
        }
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

    private List<QuizCommand> extractQuizCommands(ConverseResponse response, Span span) {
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
        if (captureContent) {
            span.setAttribute("gen_ai.completion", json);
        }

        List<QuizCommand> quizzes;
        try {
            Map<String, Object> parsed = objectMapper.readValue(json, new TypeReference<>() {});
            quizzes = objectMapper.convertValue(
                    parsed.get("quizzes"), new TypeReference<List<QuizCommand>>() {});
        } catch (Exception e) {
            // raw 응답은 로그에 남기지 않는다 — 길이만 기록 (NFR-06)
            log.error("LLM 응답 파싱 실패 [중단 사유: {}, 응답 길이: {}]", stopReason, json.length(), e);
            throw new QuizJsonParseException(stopReason, e);
        }
        List<QuizCommand> valid = sanitize(quizzes);
        span.setAttribute("langsmith.metadata.quiz_count", valid.size());
        span.setAttribute("langsmith.metadata.quiz_dropped_count", quizzes.size() - valid.size());
        span.setAttribute("langsmith.metadata.quiz_premise_flagged_count", logPremisePhrasing(valid));
        return valid;
    }

    // 객관식 전제 표현("다음 중 옳은 것은?" 류) 문항을 감지해 로그로만 남긴다 (DEV-268).
    // 계측 단계이므로 드롭하지 않는다 — 프롬프트가 1차 차단하고, 여기서 누수율을 관측한다.
    // 질문 원문은 LLM 생성 콘텐츠라 capture-content 활성 시에만 남긴다 (NFR-06). 표현 자체는 일반 어구라 항상 남긴다.
    private int logPremisePhrasing(List<QuizCommand> quizzes) {
        int flagged = 0;
        for (QuizCommand quiz : quizzes) {
            List<String> phrases = McqPremisePolicy.findPremisePhrases(quiz.question());
            if (phrases.isEmpty()) {
                continue;
            }
            flagged++;
            if (captureContent) {
                log.warn("객관식 전제 표현 문항 감지 (드롭 안 함) [표현={}, 질문={}]", phrases, quiz.question());
            } else {
                log.warn("객관식 전제 표현 문항 감지 (드롭 안 함) [표현={}]", phrases);
            }
        }
        return flagged;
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
