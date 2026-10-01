package kr.moondeuk.api.review.generation.infrastructure.ai.bedrock;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.api.trace.Tracer;
import io.opentelemetry.context.Scope;
import kr.moondeuk.api.content.domain.FileType;
import kr.moondeuk.api.content.domain.ImageDeliveryLimits;
import kr.moondeuk.api.content.infrastructure.office.OfficeTextExtractor;
import kr.moondeuk.api.content.domain.ImageType;
import kr.moondeuk.api.review.generation.application.dto.ConceptExtraction;
import kr.moondeuk.api.review.generation.application.dto.SegmentImportance;
import kr.moondeuk.api.review.quiz.domain.QuizCommand;
import kr.moondeuk.api.review.quiz.exception.NoValidQuizException;
import kr.moondeuk.api.review.generation.exception.BedrockApiException;
import kr.moondeuk.api.review.generation.exception.EmptyQuizSourceException;
import kr.moondeuk.api.review.generation.exception.QuizJsonParseException;
import kr.moondeuk.api.review.generation.domain.McqPremisePolicy;
import kr.moondeuk.api.review.generation.domain.RefusalQuizPolicy;
import kr.moondeuk.api.review.generation.infrastructure.S3.S3ContentReader;
import kr.moondeuk.api.review.generation.infrastructure.ai.LlmClient;
import kr.moondeuk.api.review.generation.infrastructure.ai.LlmSpanMetadata;
import kr.moondeuk.api.review.generation.infrastructure.ai.QuizPromptProvider;
import kr.moondeuk.api.review.generation.infrastructure.ai.QuizSourceDocument;
import kr.moondeuk.api.review.generation.infrastructure.ai.QuizSourceImage;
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
import software.amazon.awssdk.services.bedrockruntime.model.ImageBlock;
import software.amazon.awssdk.services.bedrockruntime.model.ImageFormat;
import software.amazon.awssdk.services.bedrockruntime.model.ImageSource;
import software.amazon.awssdk.services.bedrockruntime.model.Message;
import software.amazon.awssdk.services.bedrockruntime.model.OutputFormatStructure;
import software.amazon.awssdk.services.bedrockruntime.model.OutputFormatType;
import software.amazon.awssdk.services.bedrockruntime.model.StopReason;
import software.amazon.awssdk.services.bedrockruntime.model.SystemContentBlock;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

@Slf4j
@Component("sdkBedrockLlmClient")
public class SdkBedrockLlmClient implements LlmClient {

    // Bedrock 네이티브 구조화 출력(constrained decoding)용 스키마. Claude 4.5 계열 이상에서만 지원된다.
    // s3Location 문서 참조는 Nova 전용이라 문서는 S3에서 바이트로 내려받아 첨부한다.
    // minItems/maxItems 등 배열 제약 키워드는 Bedrock 구조화 출력이 400으로 거부한다 —
    // 개수 제약은 프롬프트(정확히 4개·최대 30문제) + sanitize 후처리로 강제한다.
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

    // 폴더 제목 생성(DEV-567) — 제목 하나 응답 스키마. 길이 제약은 프롬프트 + FolderNamingPolicy 절단으로 강제한다.
    static final String FOLDER_TITLE_SCHEMA = """
            {
              "type": "object",
              "properties": {
                "title": {"type": "string", "description": "자료 주제를 요약한 간결한 명사구 제목 (15자 내외, 최대 30자)"}
              },
              "required": ["title"],
              "additionalProperties": false
            }
            """;

    // 제목은 짧다 — 공용 상한(maxTokens)을 쓰지 않고 작게 잡아 모델 폭주를 차단한다.
    static final int FOLDER_TITLE_MAX_TOKENS = 256;

    // 클러스터 실험(DEV-417) — 학습 목표·핵심 개념 목록 추출 응답 스키마
    static final String CONCEPT_SCHEMA = """
            {
              "type": "object",
              "properties": {
                "learningGoal": {"type": "string", "description": "학습 목표·핵심 주제 요약 (500자 이내)"},
                "concepts": {
                  "type": "array",
                  "items": {"type": "string", "description": "핵심 개념 하나 — '개념명: 한 줄 정의'"}
                }
              },
              "required": ["learningGoal", "concepts"],
              "additionalProperties": false
            }
            """;

    // DEV-415 적층 실험 — 세그먼트별 출제 키워드 배분 응답 스키마 (segment는 1부터 시작하는 번호)
    static final String IMPORTANCE_SCHEMA = """
            {
              "type": "object",
              "properties": {
                "segments": {
                  "type": "array",
                  "items": {
                    "type": "object",
                    "properties": {
                      "segment": {"type": "integer", "description": "1부터 시작하는 세그먼트 번호"},
                      "weight": {"type": "integer", "description": "출제 중요도 0~10 (0이면 출제 안 함)"},
                      "reason": {"type": "string", "description": "판단 근거 한 줄"}
                    },
                    "required": ["segment", "weight", "reason"],
                    "additionalProperties": false
                  }
                }
              },
              "required": ["segments"],
              "additionalProperties": false
            }
            """;

    private static final int MAX_QUIZ_COUNT = 30;
    private static final int CHOICE_COUNT = 4;

    private final BedrockRuntimeClient bedrockClient;
    private final QuizPromptProvider promptProvider;
    private final S3ContentReader s3ContentReader;
    private final Tracer tracer;
    private final LlmSpanMetadata metadata;
    private final ObjectMapper objectMapper = new ObjectMapper();
    private static final OfficeTextExtractor OFFICE_TEXT = new OfficeTextExtractor();
    private final String modelId;
    private final int maxTokens;
    private final int summaryMaxTokens;
    private final boolean captureContent;
    private final ImageDeliveryLimits imageDeliveryLimits;
    private final BedrockGenerationRetry retry;

    public SdkBedrockLlmClient(BedrockRuntimeClient bedrockClient,
                               QuizPromptProvider promptProvider,
                               S3ContentReader s3ContentReader,
                               Tracer tracer,
                               LlmSpanMetadata metadata,
                               @Value("${app.ai.bedrock.sdk.model-id}") String modelId,
                               @Value("${app.ai.bedrock.sdk.max-tokens}") int maxTokens,
                               @Value("${app.ai.bedrock.stacked.summary-max-tokens:8192}") int summaryMaxTokens,
                               @Value("${app.observability.genai.capture-content}") boolean captureContent,
                               ImageDeliveryLimits imageDeliveryLimits,
                               BedrockGenerationRetry retry) {
        this.bedrockClient = bedrockClient;
        this.promptProvider = promptProvider;
        this.s3ContentReader = s3ContentReader;
        this.tracer = tracer;
        this.metadata = metadata;
        this.modelId = modelId;
        this.maxTokens = maxTokens;
        this.summaryMaxTokens = summaryMaxTokens;
        this.captureContent = captureContent;
        this.imageDeliveryLimits = imageDeliveryLimits;
        this.retry = retry;
    }

    @Override
    public List<QuizCommand> generateQuizCommands(QuizSourceDocument source, String query) {
        Span span = tracer.spanBuilder("chat " + modelId).startSpan();
        tagWorkbench(span);
        try (Scope ignored = span.makeCurrent()) {
            span.setAttribute("gen_ai.system", "aws.bedrock");
            metadata.tagDefaults(span);
            span.setAttribute("gen_ai.operation.name", "chat");
            span.setAttribute("gen_ai.request.model", modelId);
            span.setAttribute("gen_ai.request.max_tokens", maxTokens);
            // Brave(MDC) traceId를 실어 Loki 로그와 LangSmith 런을 교차 추적한다.
            String appTraceId = MDC.get("traceId");
            if (appTraceId != null) {
                metadata.tag(span, "app_trace_id", appTraceId);
            }
            return doGenerate(source, query, span);
        } catch (RuntimeException e) {
            span.recordException(e);
            span.setStatus(StatusCode.ERROR);
            span.setAttribute("error.type", e.getClass().getSimpleName());
            if (e.getCause() instanceof AwsServiceException aws) {
                metadata.tag(span, "aws_error_code", awsErrorCode(aws));
                metadata.tag(span, "http_status", aws.statusCode());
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

    // DEV-415 적층 실험 — 지정 모델로 평문 요약 1회. 구조화 출력 없이 텍스트만 받는다 (OSS 모델 호환).
    // 호출별 상한(호출자가 목표 길이에서 유도)을 적용하되 전역 상한(summary-max-tokens)을 넘지 않는다.
    // 추론 모델이 생각 토큰으로 상한을 전부 소모하면 텍스트가 빈다 — 전역 상한으로 1회 재시도 후 실패.
    @Override
    public String summarize(String summaryModelId, String systemPrompt, String userPrompt, int maxOutputTokens) {
        int effectiveMaxTokens = Math.min(maxOutputTokens, summaryMaxTokens);
        String summary = trySummarize(summaryModelId, systemPrompt, userPrompt, effectiveMaxTokens);
        if (summary == null && effectiveMaxTokens < summaryMaxTokens) {
            log.warn("요약 텍스트 없음 [model={}, maxTokens={}] — 전역 상한({})으로 재시도",
                    summaryModelId, effectiveMaxTokens, summaryMaxTokens);
            summary = trySummarize(summaryModelId, systemPrompt, userPrompt, summaryMaxTokens);
        }
        if (summary == null) {
            throw new BedrockApiException("EMPTY_SUMMARY", 200, null);
        }
        return summary;
    }

    // 요약 1회 시도 — 텍스트 블록이 없으면 null (호출자가 재시도·실패 판단)
    private String trySummarize(String summaryModelId, String systemPrompt, String userPrompt,
                                int effectiveMaxTokens) {
        Span span = tracer.spanBuilder("chat " + summaryModelId).startSpan();
        tagWorkbench(span);
        try (Scope ignored = span.makeCurrent()) {
            span.setAttribute("gen_ai.system", "aws.bedrock");
            metadata.tagDefaults(span);
            span.setAttribute("gen_ai.operation.name", "chat");
            span.setAttribute("gen_ai.request.model", summaryModelId);
            span.setAttribute("gen_ai.request.max_tokens", effectiveMaxTokens);
            if (captureContent) {
                span.setAttribute("gen_ai.prompt", systemPrompt + "\n\n" + userPrompt);
            }
            ConverseResponse response = retry.run("summarize", () -> {
                try {
                    return bedrockClient.converse(request -> request
                            .modelId(summaryModelId)
                            .system(SystemContentBlock.fromText(systemPrompt))
                            .messages(Message.builder()
                                    .role(ConversationRole.USER)
                                    .content(ContentBlock.fromText(userPrompt))
                                    .build())
                            .inferenceConfig(config -> config.maxTokens(effectiveMaxTokens)));
                } catch (AwsServiceException e) {
                    log.error("Bedrock 요약 호출 실패 [{} / HTTP {} / model={}]",
                            awsErrorCode(e), e.statusCode(), summaryModelId, e);
                    throw new BedrockApiException(awsErrorCode(e), e.statusCode(), e);
                } catch (SdkClientException e) {
                    log.error("Bedrock 연결 실패: {}", e.getMessage(), e);
                    throw new BedrockApiException(e);
                }
            });
            tagUsage(span, response, summaryModelId);
            String summary = response.output().message().content().stream()
                    .map(ContentBlock::text)
                    .filter(text -> text != null && !text.isBlank())
                    .findFirst()
                    .orElse(null);
            // 상한에 잘린 요약은 마지막 완결 줄까지만 남긴다 — 문장 중간에 끊긴 꼬리가
            // 임베딩·배분에 들어가지 않도록 (개조식 출력 전제라 줄 단위로 자른다)
            if (summary != null && response.stopReason() == StopReason.MAX_TOKENS) {
                int lastLineBreak = summary.lastIndexOf('\n');
                if (lastLineBreak > 0) {
                    summary = summary.substring(0, lastLineBreak).strip();
                }
            }
            if (captureContent && summary != null) {
                span.setAttribute("gen_ai.completion", summary);
            }
            return summary;
        } catch (RuntimeException e) {
            span.recordException(e);
            span.setStatus(StatusCode.ERROR);
            span.setAttribute("error.type", e.getClass().getSimpleName());
            throw e;
        } finally {
            span.end();
        }
    }

    // PDF 텍스트 변환(DEV-422) — 문서 URL(S3)의 PDF 를 문서 블록으로 첨부해 텍스트를 받는다. 구조화 출력 없음.
    @Override
    public String transcribeDocument(String transcribeModelId, String documentUrl, String systemPrompt,
                                     String userPrompt, int maxOutputTokens) {
        Span span = tracer.spanBuilder("chat " + transcribeModelId).startSpan();
        tagWorkbench(span);
        try (Scope ignored = span.makeCurrent()) {
            span.setAttribute("gen_ai.system", "aws.bedrock");
            metadata.tagDefaults(span);
            span.setAttribute("gen_ai.operation.name", "chat");
            span.setAttribute("gen_ai.request.model", transcribeModelId);
            span.setAttribute("gen_ai.request.max_tokens", maxOutputTokens);
            metadata.tag(span, "document_name", extractFileName(documentUrl));
            byte[] documentBytes = s3ContentReader.download(documentUrl);
            metadata.tag(span, "document_size_bytes", documentBytes.length);
            if (captureContent) {
                span.setAttribute("gen_ai.prompt", systemPrompt + "\n\n" + userPrompt);
            }
            List<ContentBlock> blocks = new ArrayList<>();
            blocks.add(ContentBlock.fromDocument(DocumentBlock.builder()
                    .format(DocumentFormat.PDF)
                    .name("study-material")
                    .source(DocumentSource.fromBytes(SdkBytes.fromByteArray(documentBytes)))
                    .build()));
            blocks.add(ContentBlock.fromText(userPrompt));
            ConverseResponse response = retry.run("transcribe", () -> {
                try {
                    return bedrockClient.converse(request -> request
                            .modelId(transcribeModelId)
                            .system(SystemContentBlock.fromText(systemPrompt))
                            .messages(Message.builder().role(ConversationRole.USER).content(blocks).build())
                            .inferenceConfig(config -> config.maxTokens(maxOutputTokens)));
                } catch (AwsServiceException e) {
                    log.error("Bedrock 텍스트 변환 호출 실패 [{} / HTTP {} / model={}]", awsErrorCode(e),
                            e.statusCode(), transcribeModelId, e);
                    throw new BedrockApiException(awsErrorCode(e), e.statusCode(), e);
                } catch (SdkClientException e) {
                    log.error("Bedrock 연결 실패: {}", e.getMessage(), e);
                    throw new BedrockApiException(e);
                }
            });
            tagUsage(span, response, transcribeModelId);
            String text = response.output().message().content().stream()
                    .map(ContentBlock::text)
                    .filter(t -> t != null && !t.isBlank())
                    .findFirst()
                    .orElse("");
            if (response.stopReason() == StopReason.MAX_TOKENS) {
                log.warn("텍스트 변환 출력이 상한에 잘림 [model={}, maxTokens={}, document={}]", transcribeModelId,
                        maxOutputTokens, extractFileName(documentUrl));
            }
            if (captureContent) {
                span.setAttribute("gen_ai.completion", text);
            }
            return text;
        } catch (RuntimeException e) {
            span.recordException(e);
            span.setStatus(StatusCode.ERROR);
            span.setAttribute("error.type", e.getClass().getSimpleName());
            throw e;
        } finally {
            span.end();
        }
    }

    // DEV-415 적층 실험 — 세그먼트 원문(메모리 상 마크다운)에서 v4와 동일 프롬프트·스키마로 생성.
    // 생성 모델은 기본 프로덕션 modelId — 워크벤치(DEV-442)는 모델 ID를 받는 오버로드로 바꿔 쓴다.
    @Override
    public List<QuizCommand> generateQuizCommandsFromMarkdown(String markdown) {
        return generateFromMarkdown(modelId, markdown, promptProvider.userPrompt(""));
    }

    // 키워드 지시를 v4 사용자 프롬프트 뒤에 덧붙인다 — 문항 수는 키워드 지시가 우선한다고 지시문에 명시.
    @Override
    public List<QuizCommand> generateQuizCommandsFromMarkdown(String markdown, String keywordInstruction) {
        return generateQuizCommandsFromMarkdown(modelId, markdown, keywordInstruction);
    }

    // 워크벤치(DEV-442) — 생성 모델을 실험 변수로. keywordInstruction이 null이면 v4와 동일한 통째 생성 프롬프트
    @Override
    public List<QuizCommand> generateQuizCommandsFromMarkdown(String generationModelId, String markdown,
                                                              String keywordInstruction) {
        String userPrompt = promptProvider.userPrompt("");
        if (keywordInstruction != null) {
            userPrompt += "\n\n" + keywordInstruction;
        }
        return generateFromMarkdown(generationModelId, markdown, userPrompt);
    }

    private List<QuizCommand> generateFromMarkdown(String generationModelId, String markdown, String userPromptText) {
        Span span = tracer.spanBuilder("chat " + generationModelId).startSpan();
        tagWorkbench(span);
        try (Scope ignored = span.makeCurrent()) {
            span.setAttribute("gen_ai.system", "aws.bedrock");
            metadata.tagDefaults(span);
            span.setAttribute("gen_ai.operation.name", "chat");
            span.setAttribute("gen_ai.request.model", generationModelId);
            span.setAttribute("gen_ai.request.max_tokens", maxTokens);
            byte[] documentBytes = markdown.getBytes(StandardCharsets.UTF_8);
            requireNonEmptyDocument(documentBytes, DocumentFormat.MD);
            metadata.tag(span, "document_size_bytes", documentBytes.length);
            // v4 doGenerate와 동일한 문서-먼저 블록 순서 — 이미지 없음
            List<ContentBlock> blocks = new ArrayList<>();
            blocks.add(ContentBlock.fromDocument(DocumentBlock.builder()
                    .format(DocumentFormat.MD)
                    .name("study-material")
                    .source(DocumentSource.fromBytes(SdkBytes.fromByteArray(documentBytes)))
                    .build()));
            blocks.add(ContentBlock.fromText(userPromptText));
            ConverseResponse response;
            long converseStart = System.nanoTime();
            try {
                response = bedrockClient.converse(request -> request
                        .modelId(generationModelId)
                        .system(SystemContentBlock.fromText(promptProvider.systemPrompt()))
                        .messages(Message.builder().role(ConversationRole.USER).content(blocks).build())
                        .outputConfig(output -> output.textFormat(format -> format
                                .type(OutputFormatType.JSON_SCHEMA)
                                .structure(OutputFormatStructure.fromJsonSchema(schema -> schema
                                        .name("quizzes")
                                        .description("생성된 퀴즈 목록")
                                        .schema(QUIZZES_SCHEMA)))))
                        .inferenceConfig(config -> config.maxTokens(maxTokens)));
            } catch (AwsServiceException e) {
                String errorCode = awsErrorCode(e);
                String awsMessage = e.awsErrorDetails() != null
                        ? e.awsErrorDetails().errorMessage() : e.getMessage();
                log.error("Bedrock 호출 실패 [{} / HTTP {}]: {}", errorCode, e.statusCode(), awsMessage, e);
                throw new BedrockApiException(errorCode, e.statusCode(), e);
            } catch (SdkClientException e) {
                log.error("Bedrock 연결 실패: {}", e.getMessage(), e);
                throw new BedrockApiException(e);
            }
            metadata.tag(span, "bedrock_ms", elapsedMs(converseStart));
            tagUsage(span, response, generationModelId);
            return extractQuizCommands(response, span);
        } catch (RuntimeException e) {
            span.recordException(e);
            span.setStatus(StatusCode.ERROR);
            span.setAttribute("error.type", e.getClass().getSimpleName());
            throw e;
        } finally {
            span.end();
        }
    }

    // 세그먼트 중요도 평가 (DEV-442) — 문항 수 배분은 코드가 가중치로 산출한다. 모델 ID가 null이면 프로덕션 기본 모델.
    @Override
    public List<SegmentImportance> rateSegments(String requestedModelId, String systemPrompt, String userPrompt,
                                                int segmentCount) {
        String generationModelId = requestedModelId != null ? requestedModelId : modelId;
        Span span = tracer.spanBuilder("chat " + generationModelId).startSpan();
        tagWorkbench(span);
        try (Scope ignored = span.makeCurrent()) {
            span.setAttribute("gen_ai.system", "aws.bedrock");
            metadata.tagDefaults(span);
            span.setAttribute("gen_ai.operation.name", "chat");
            span.setAttribute("gen_ai.request.model", generationModelId);
            span.setAttribute("gen_ai.request.max_tokens", maxTokens);
            if (captureContent) {
                span.setAttribute("gen_ai.prompt", systemPrompt + "\n\n" + userPrompt);
            }
            ConverseResponse response;
            try {
                response = bedrockClient.converse(request -> request
                        .modelId(generationModelId)
                        .system(SystemContentBlock.fromText(systemPrompt))
                        .messages(Message.builder()
                                .role(ConversationRole.USER)
                                .content(ContentBlock.fromText(userPrompt))
                                .build())
                        .outputConfig(output -> output.textFormat(format -> format
                                .type(OutputFormatType.JSON_SCHEMA)
                                .structure(OutputFormatStructure.fromJsonSchema(schema -> schema
                                        .name("importance")
                                        .description("세그먼트별 출제 중요도")
                                        .schema(IMPORTANCE_SCHEMA)))))
                        .inferenceConfig(config -> config.maxTokens(maxTokens)));
            } catch (AwsServiceException e) {
                log.error("Bedrock 중요도 평가 호출 실패 [{} / HTTP {}]", awsErrorCode(e), e.statusCode(), e);
                throw new BedrockApiException(awsErrorCode(e), e.statusCode(), e);
            } catch (SdkClientException e) {
                log.error("Bedrock 연결 실패: {}", e.getMessage(), e);
                throw new BedrockApiException(e);
            }
            tagUsage(span, response, generationModelId);
            return extractImportance(response, segmentCount, span);
        } catch (RuntimeException e) {
            span.recordException(e);
            span.setStatus(StatusCode.ERROR);
            span.setAttribute("error.type", e.getClass().getSimpleName());
            throw e;
        } finally {
            span.end();
        }
    }

    // 중요도 JSON을 세그먼트 번호(1-base) 순 목록으로 변환 — 응답에 없는 번호는 weight 0, 범위 밖 번호는 무시
    private List<SegmentImportance> extractImportance(ConverseResponse response, int segmentCount, Span span) {
        String json = response.output().message().content().stream()
                .map(ContentBlock::text)
                .filter(text -> text != null && !text.isBlank())
                .findFirst()
                .orElseThrow(() -> new QuizJsonParseException(response.stopReasonAsString(), null));
        if (captureContent) {
            span.setAttribute("gen_ai.completion", json);
        }
        List<SegmentImportance> result = new ArrayList<>();
        for (int i = 0; i < segmentCount; i++) {
            result.add(new SegmentImportance(i + 1, 0, ""));
        }
        try {
            Map<String, Object> parsed = objectMapper.readValue(json, new TypeReference<>() {});
            List<Map<String, Object>> segments = objectMapper.convertValue(
                    parsed.get("segments"), new TypeReference<>() {});
            for (Map<String, Object> entry : segments) {
                int index = ((Number) entry.get("segment")).intValue() - 1;
                if (index >= 0 && index < segmentCount) {
                    Object reason = entry.get("reason");
                    result.set(index, new SegmentImportance(index + 1, ((Number) entry.get("weight")).intValue(),
                            reason == null ? "" : reason.toString()));
                }
            }
        } catch (Exception e) {
            log.error("중요도 응답 파싱 실패 [응답 길이: {}]", json.length(), e);
            throw new QuizJsonParseException(response.stopReasonAsString(), e);
        }
        return result;
    }

    // 클러스터 실험(DEV-417) — 문서 전문 1회 호출로 학습 목표·개념 목록을 JSON 스키마로 강제 추출. 모델 ID가 null이면 프로덕션 기본 모델.
    @Override
    public ConceptExtraction extractConcepts(String requestedModelId, String systemPrompt, String userPrompt) {
        String generationModelId = requestedModelId != null ? requestedModelId : modelId;
        Span span = tracer.spanBuilder("chat " + generationModelId).startSpan();
        tagWorkbench(span);
        try (Scope ignored = span.makeCurrent()) {
            span.setAttribute("gen_ai.system", "aws.bedrock");
            metadata.tagDefaults(span);
            span.setAttribute("gen_ai.operation.name", "chat");
            span.setAttribute("gen_ai.request.model", generationModelId);
            span.setAttribute("gen_ai.request.max_tokens", maxTokens);
            if (captureContent) {
                span.setAttribute("gen_ai.prompt", systemPrompt + "\n\n" + userPrompt);
            }
            return retry.run("extract_concepts", () -> {
                ConverseResponse response;
                try {
                    response = bedrockClient.converse(request -> request
                            .modelId(generationModelId)
                            .system(SystemContentBlock.fromText(systemPrompt))
                            .messages(Message.builder()
                                    .role(ConversationRole.USER)
                                    .content(ContentBlock.fromText(userPrompt))
                                    .build())
                            .outputConfig(output -> output.textFormat(format -> format
                                    .type(OutputFormatType.JSON_SCHEMA)
                                    .structure(OutputFormatStructure.fromJsonSchema(schema -> schema
                                            .name("concepts")
                                            .description("학습 목표와 핵심 개념 목록")
                                            .schema(CONCEPT_SCHEMA)))))
                            .inferenceConfig(config -> config.maxTokens(maxTokens)));
                } catch (AwsServiceException e) {
                    log.error("Bedrock 개념 추출 호출 실패 [{} / HTTP {}]", awsErrorCode(e), e.statusCode(), e);
                    throw new BedrockApiException(awsErrorCode(e), e.statusCode(), e);
                } catch (SdkClientException e) {
                    log.error("Bedrock 연결 실패: {}", e.getMessage(), e);
                    throw new BedrockApiException(e);
                }
                tagUsage(span, response, generationModelId);
                return extractConcepts(response, span);
            });
        } catch (RuntimeException e) {
            span.recordException(e);
            span.setStatus(StatusCode.ERROR);
            span.setAttribute("error.type", e.getClass().getSimpleName());
            throw e;
        } finally {
            span.end();
        }
    }

    // 폴더 제목 생성(DEV-567) — 퀴즈 질문 목록 1회 호출로 제목 하나를 JSON 스키마로 강제 추출.
    @Override
    public String generateFolderTitle(String titleModelId, String systemPrompt, String userPrompt) {
        Span span = tracer.spanBuilder("chat " + titleModelId).startSpan();
        tagWorkbench(span);
        try (Scope ignored = span.makeCurrent()) {
            span.setAttribute("gen_ai.system", "aws.bedrock");
            metadata.tagDefaults(span);
            span.setAttribute("gen_ai.operation.name", "chat");
            span.setAttribute("gen_ai.request.model", titleModelId);
            span.setAttribute("gen_ai.request.max_tokens", FOLDER_TITLE_MAX_TOKENS);
            if (captureContent) {
                span.setAttribute("gen_ai.prompt", systemPrompt + "\n\n" + userPrompt);
            }
            return retry.run("folder_title", () -> {
                ConverseResponse response;
                try {
                    response = bedrockClient.converse(request -> request
                            .modelId(titleModelId)
                            .system(SystemContentBlock.fromText(systemPrompt))
                            .messages(Message.builder()
                                    .role(ConversationRole.USER)
                                    .content(ContentBlock.fromText(userPrompt))
                                    .build())
                            .outputConfig(output -> output.textFormat(format -> format
                                    .type(OutputFormatType.JSON_SCHEMA)
                                    .structure(OutputFormatStructure.fromJsonSchema(schema -> schema
                                            .name("folder_title")
                                            .description("학습 자료 폴더 제목")
                                            .schema(FOLDER_TITLE_SCHEMA)))))
                            .inferenceConfig(config -> config.maxTokens(FOLDER_TITLE_MAX_TOKENS)));
                } catch (AwsServiceException e) {
                    log.error("Bedrock 폴더 제목 호출 실패 [{} / HTTP {}]", awsErrorCode(e), e.statusCode(), e);
                    throw new BedrockApiException(awsErrorCode(e), e.statusCode(), e);
                } catch (SdkClientException e) {
                    log.error("Bedrock 연결 실패: {}", e.getMessage(), e);
                    throw new BedrockApiException(e);
                }
                tagUsage(span, response, titleModelId);
                return extractFolderTitle(response, span);
            });
        } catch (RuntimeException e) {
            span.recordException(e);
            span.setStatus(StatusCode.ERROR);
            span.setAttribute("error.type", e.getClass().getSimpleName());
            throw e;
        } finally {
            span.end();
        }
    }

    // 제목 JSON → 문자열. 비어 있으면 그대로 돌려준다 — 폴백(기존 이름 유지)은 호출자 몫.
    private String extractFolderTitle(ConverseResponse response, Span span) {
        String json = response.output().message().content().stream()
                .map(ContentBlock::text)
                .filter(text -> text != null && !text.isBlank())
                .findFirst()
                .orElseThrow(() -> new QuizJsonParseException(response.stopReasonAsString(), null));
        if (captureContent) {
            span.setAttribute("gen_ai.completion", json);
        }
        try {
            Map<String, Object> parsed = objectMapper.readValue(json, new TypeReference<>() {});
            Object title = parsed.get("title");
            return title == null ? "" : title.toString();
        } catch (Exception e) {
            log.error("폴더 제목 응답 파싱 실패 [응답 길이: {}]", json.length(), e);
            throw new QuizJsonParseException(response.stopReasonAsString(), e);
        }
    }

    // 개념 JSON → DTO. 빈 문자열 개념은 버린다
    private ConceptExtraction extractConcepts(ConverseResponse response, Span span) {
        String json = response.output().message().content().stream()
                .map(ContentBlock::text)
                .filter(text -> text != null && !text.isBlank())
                .findFirst()
                .orElseThrow(() -> new QuizJsonParseException(response.stopReasonAsString(), null));
        if (captureContent) {
            span.setAttribute("gen_ai.completion", json);
        }
        try {
            Map<String, Object> parsed = objectMapper.readValue(json, new TypeReference<>() {});
            List<String> concepts = objectMapper.convertValue(parsed.get("concepts"),
                    new TypeReference<List<String>>() {});
            Object goal = parsed.get("learningGoal");
            return new ConceptExtraction(goal == null ? "" : goal.toString(),
                    concepts == null ? List.of() : concepts.stream()
                            .filter(concept -> concept != null && !concept.isBlank())
                            .map(String::strip)
                            .toList());
        } catch (Exception e) {
            log.error("개념 추출 응답 파싱 실패 [응답 길이: {}]", json.length(), e);
            throw new QuizJsonParseException(response.stopReasonAsString(), e);
        }
    }

    private List<QuizCommand> doGenerate(QuizSourceDocument source, String query, Span span) {
        String documentUrl = source.documentUrl();
        // 프리사인 URL 쿼리스트링에는 서명 자격증명이 있으므로 URL 전체가 아닌 파일 이름만 남긴다.
        metadata.tag(span, "document_name", extractFileName(documentUrl));
        metadata.tag(span, "document_format", inferFormat(documentUrl).toString());

        long downloadStart = System.nanoTime();
        byte[] documentBytes = s3ContentReader.download(documentUrl);
        metadata.tag(span, "download_ms", elapsedMs(downloadStart));
        metadata.tag(span, "document_size_bytes", documentBytes.length);
        // 빈 문서를 그대로 보내면 Bedrock ValidationException(비실용적 메시지)으로 실패한다.
        // 업로드 시점 검증을 통과한 기존 0바이트 객체·S3 변조에 대한 최종 방어선.
        requireNonEmptyDocument(documentBytes, inferFormat(documentUrl));

        // 첨부 가능한 것(OTHER 제외) 중 앞에서부터 상한(요청당 20장)까지만 첨부한다.
        // 21장짜리 문서로 퀴즈를 못 만드는 건 과하다 — 초과분은 절단하되 조용히 넘어가지 않는다.
        List<QuizSourceImage> attachable = source.images().stream()
                .filter(image -> image.type().isAttachable())
                .toList();
        List<QuizSourceImage> attached = attachable.stream()
                .limit(imageDeliveryLimits.maxCount())
                .toList();
        if (attachable.size() > attached.size()) {
            log.warn("이미지 개수 상한 절단: 첨부 가능 {}장 중 앞 {}장만 첨부 [document={}]",
                    attachable.size(), attached.size(), extractFileName(documentUrl));
        }
        // 페이지의 이미지 부하 관측용 — OTHER(미첨부)도 개수·크기·축소 통계에는 포함한다.
        metadata.tag(span, "image_count", source.images().size());
        if (!source.images().isEmpty()) {
            metadata.tagDoubles(span, "image_sizes_mb",
                    source.images().stream().map(image -> toMegabytes(image.size())).toList());
            metadata.tagBooleans(span, "image_downscaled",
                    source.images().stream().map(QuizSourceImage::downscaled).toList());
        }
        metadata.tag(span, "image_attached_count", attached.size());
        metadata.tag(span, "image_truncated_count", attachable.size() - attached.size());

        String systemPrompt = promptProvider.systemPrompt();
        String userPrompt = promptProvider.userPrompt(query);
        if (captureContent) {
            span.setAttribute("gen_ai.prompt", systemPrompt + "\n\n" + userPrompt);
        }

        // 문서 → 이미지들 → 지시문 순서 (기존 문서-먼저 관례 유지)
        List<ContentBlock> blocks = new ArrayList<>();
        blocks.add(ContentBlock.fromDocument(DocumentBlock.builder()
                .format(inferFormat(documentUrl))
                .name("study-material")
                .source(DocumentSource.fromBytes(SdkBytes.fromByteArray(
                        markImageReferences(documentBytes, source.images(), attached))))
                .build()));
        for (QuizSourceImage image : attached) {
            // 우리 S3에서의 다운로드 실패는 인프라 결함 — 건너뛰지 않고 예외로 올린다.
            // s3Location 참조는 Nova 계열만 지원하므로 바이트 인라인이 유일한 선택.
            blocks.add(ContentBlock.fromImage(ImageBlock.builder()
                    .format(toImageFormat(image.type()))
                    .source(ImageSource.fromBytes(SdkBytes.fromByteArray(s3ContentReader.download(image.url()))))
                    .build()));
        }
        blocks.add(ContentBlock.fromText(userPrompt));

        Message message = Message.builder()
                .role(ConversationRole.USER)
                .content(blocks)
                .build();

        // 재시도 단위는 converse + 파싱 — 문서 다운로드·블록 구성은 위에서 끝나 다시 하지 않는다 (DEV-576)
        return retry.run("generate", () -> {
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

            metadata.tag(span, "bedrock_ms", elapsedMs(converseStart));
            tagUsage(span, response);
            return extractQuizCommands(response, span);
        });
    }

    // 워크벤치 실행 중이면 스팬에 run·파이프라인을 남긴다 — 관측 플랫폼에서 실행별 비용을 골라내는 키 (DEV-442)
    private void tagWorkbench(Span span) {
        String runId = kr.moondeuk.api.review.workbench.application.WorkbenchTraceContext.runId();
        if (runId != null) {
            metadata.tag(span, kr.moondeuk.api.review.workbench.application.WorkbenchTraceContext.RUN_ID, runId);
            String pipeline = kr.moondeuk.api.review.workbench.application.WorkbenchTraceContext.pipeline();
            if (pipeline != null) {
                metadata.tag(span, kr.moondeuk.api.review.workbench.application.WorkbenchTraceContext.PIPELINE,
                        pipeline);
            }
        }
    }

    // MiB 환산(3.75MB 상한 표기와 동일 기준), 소수 3자리 반올림 — LangSmith 표시용
    private static double toMegabytes(long bytes) {
        return Math.round(bytes / 1_048_576.0 * 1000.0) / 1000.0;
    }

    private static long elapsedMs(long startNanos) {
        return (System.nanoTime() - startNanos) / 1_000_000;
    }

    private void tagUsage(Span span, ConverseResponse response) {
        tagUsage(span, response, modelId);
    }

    // 적층 실험(DEV-415)은 요약 모델이 호출마다 달라서 실제 사용한 모델을 명시해 남긴다 —
    // 비용 집계 로그가 프로덕션 모델로 오염되지 않게.
    private void tagUsage(Span span, ConverseResponse response, String usedModelId) {
        if (response.usage() != null) {
            span.setAttribute("gen_ai.usage.input_tokens", response.usage().inputTokens());
            span.setAttribute("gen_ai.usage.output_tokens", response.usage().outputTokens());
            span.setAttribute("gen_ai.usage.total_tokens", response.usage().totalTokens());
            // 트레이싱 비활성 환경에서도 토큰 사용량은 로그로 집계할 수 있게 남긴다 (DEV-260).
            log.info("Bedrock 토큰 사용량 [model={}]: input={}, output={}, total={}", usedModelId,
                    response.usage().inputTokens(), response.usage().outputTokens(), response.usage().totalTokens());
        }
        span.setAttribute("gen_ai.response.finish_reasons", response.stopReasonAsString());
    }

    private static String extractFileName(String documentUrl) {
        String path = documentUrl.split("[?#]")[0];
        String lastSegment = path.substring(path.lastIndexOf('/') + 1);
        return URLDecoder.decode(lastSegment, StandardCharsets.UTF_8);
    }

    // 텍스트 포맷(MD·TXT)은 공백뿐인 내용도 빈 문서로 취급하고, 오피스 문서(DOC·DOCX)는 XML 골격 때문에 길이가
    // 항상 있으므로 추출 텍스트로 판정하며, 바이너리(PDF)는 길이만 검사한다.
    // 오피스 문서를 열지 못하면(손상) OfficeDocumentParseException을 그대로 올린다 — 토큰 검사가 먼저 거르는 경로라
    // 여기까지 오는 일은 드물고, 그래도 Bedrock에 보내지는 않는다.
    private static void requireNonEmptyDocument(byte[] documentBytes, DocumentFormat format) {
        boolean empty = switch (format) {
            case MD, TXT -> new String(documentBytes, StandardCharsets.UTF_8).isBlank();
            case DOCX -> OFFICE_TEXT.extract(FileType.DOCX, documentBytes).isBlank();
            case DOC -> OFFICE_TEXT.extract(FileType.DOC, documentBytes).isBlank();
            default -> documentBytes.length == 0;
        };
        if (empty) {
            throw new EmptyQuizSourceException();
        }
    }

    // 모델은 문서 안의 S3 URL을 열어볼 수 없다 — 대응관계를 주지 않으면 도표가 여럿인 노트에서 실제로 틀린다.
    // 전달 시점에만 ![캡션](S3 URL) → ![캡션][이미지 N]으로 치환한다(N = order+1, 첨부 순서와 동일).
    // 미첨부분(OTHER·상한 절단)은 [이미지 N · 미첨부]로 표시한다 — 없는 첨부를 참조해 환각하지 않도록.
    // S3에 저장된 원본 마크다운은 URL 그대로다(앱 렌더링 계약 불변).
    private static byte[] markImageReferences(byte[] documentBytes, List<QuizSourceImage> images,
                                              List<QuizSourceImage> attached) {
        if (images.isEmpty()) {
            return documentBytes;
        }
        String document = new String(documentBytes, StandardCharsets.UTF_8);
        for (QuizSourceImage image : images) {
            String marker = attached.contains(image)
                    ? "[이미지 %d]".formatted(image.order() + 1)
                    : "[이미지 %d · 미첨부]".formatted(image.order() + 1);
            document = document.replace("(" + image.url() + ")", marker);
        }
        return document.getBytes(StandardCharsets.UTF_8);
    }

    private static ImageFormat toImageFormat(ImageType type) {
        return switch (type) {
            case PNG -> ImageFormat.PNG;
            case JPEG -> ImageFormat.JPEG;
            case GIF -> ImageFormat.GIF;
            case WEBP -> ImageFormat.WEBP;
            case OTHER -> throw new IllegalArgumentException("첨부 불가 형식: " + type);
        };
    }

    // 확장자로 문서 포맷을 추론한다 (쿼리스트링 무시). 모르면 기존 동작대로 PDF.
    // doc·docx는 Bedrock이 서버에서 텍스트로 변환해 모델에 넘긴다(DEV-475). ppt 계열은 업로드 시 PDF로 저장되므로 여기 오지 않는다.
    private static DocumentFormat inferFormat(String documentUrl) {
        String path = documentUrl.split("[?#]")[0].toLowerCase();
        if (path.endsWith(".md")) {
            return DocumentFormat.MD;
        }
        if (path.endsWith(".txt")) {
            return DocumentFormat.TXT;
        }
        if (path.endsWith(".docx")) {
            return DocumentFormat.DOCX;
        }
        if (path.endsWith(".doc")) {
            return DocumentFormat.DOC;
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
        metadata.tag(span, "quiz_count", valid.size());
        metadata.tag(span, "quiz_dropped_count", quizzes.size() - valid.size());
        metadata.tag(span, "quiz_premise_flagged_count", logPremisePhrasing(valid));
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
    // 빈 배열·거절 안내 문항은 "학습할 내용 없음" 선언으로 보고 EmptyQuizSourceException(EMPTY_CONTENT·재시도 무의미),
    // 구조 불량으로 전부 드롭되면 NoValidQuizException(AI_ERROR·재시도 가능) — 두 실패의 사유 코드가 다르다 (DEV-568).
    static List<QuizCommand> sanitize(List<QuizCommand> quizzes) {
        if (quizzes == null) {
            throw new NoValidQuizException();
        }
        if (quizzes.isEmpty()) {
            throw new EmptyQuizSourceException();
        }
        List<QuizCommand> content = quizzes.stream()
                .filter(quiz -> !RefusalQuizPolicy.isRefusal(quiz))
                .toList();
        if (content.size() < quizzes.size()) {
            log.warn("생성 거절 안내 문항 드롭 [dropped={}, remaining={}]", quizzes.size() - content.size(), content.size());
        }
        if (content.isEmpty()) {
            throw new EmptyQuizSourceException();
        }
        List<QuizCommand> valid = content.stream()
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
