package kr.moondeuk.api.review.generation.infrastructure.ai.bedrock;

import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.api.trace.Tracer;
import io.opentelemetry.context.Scope;
import kr.moondeuk.api.content.domain.ImageDeliveryLimits;
import kr.moondeuk.api.content.domain.ImageType;
import kr.moondeuk.api.review.generation.application.dto.ConceptExtraction;
import kr.moondeuk.api.review.generation.application.dto.SegmentImportance;
import kr.moondeuk.api.review.quiz.domain.QuizCommand;
import kr.moondeuk.api.review.quiz.exception.NoValidQuizException;
import kr.moondeuk.api.review.generation.exception.BedrockApiException;
import kr.moondeuk.api.review.generation.exception.EmptyQuizSourceException;
import kr.moondeuk.api.review.generation.exception.QuizJsonParseException;
import kr.moondeuk.api.review.generation.infrastructure.S3.S3ContentReader;
import kr.moondeuk.api.review.generation.infrastructure.ai.GenerationRetry;
import kr.moondeuk.api.review.generation.infrastructure.ai.LlmClient;
import kr.moondeuk.api.review.generation.infrastructure.ai.LlmResponseParser;
import kr.moondeuk.api.review.generation.infrastructure.ai.LlmSchemas;
import kr.moondeuk.api.review.generation.infrastructure.ai.LlmSpanMetadata;
import kr.moondeuk.api.review.generation.infrastructure.ai.QuizPromptProvider;
import kr.moondeuk.api.review.generation.infrastructure.ai.QuizSourceDocument;
import kr.moondeuk.api.review.generation.infrastructure.ai.QuizSourceImage;
import kr.moondeuk.api.review.generation.infrastructure.ai.QuizSourceSupport;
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

@Slf4j
@Component("sdkBedrockLlmClient")
public class SdkBedrockLlmClient implements LlmClient {

    // 제목(DEV-567)은 짧다 — 공용 상한(maxTokens)을 쓰지 않고 작게 잡아 모델 폭주를 차단한다.
    static final int FOLDER_TITLE_MAX_TOKENS = 256;
    private final BedrockRuntimeClient bedrockClient;
    private final QuizPromptProvider promptProvider;
    private final S3ContentReader s3ContentReader;
    private final Tracer tracer;
    private final LlmSpanMetadata metadata;
    private final LlmResponseParser parser;
    private final int maxTokens;
    private final int summaryMaxTokens;
    private final boolean captureContent;
    private final ImageDeliveryLimits imageDeliveryLimits;
    private final GenerationRetry retry;

    public SdkBedrockLlmClient(BedrockRuntimeClient bedrockClient,
                               QuizPromptProvider promptProvider,
                               S3ContentReader s3ContentReader,
                               Tracer tracer,
                               LlmSpanMetadata metadata,
                               @Value("${app.ai.bedrock.sdk.max-tokens}") int maxTokens,
                               @Value("${app.ai.bedrock.stacked.summary-max-tokens:8192}") int summaryMaxTokens,
                               @Value("${app.observability.genai.capture-content}") boolean captureContent,
                               ImageDeliveryLimits imageDeliveryLimits,
                               GenerationRetry retry) {
        this.bedrockClient = bedrockClient;
        this.promptProvider = promptProvider;
        this.s3ContentReader = s3ContentReader;
        this.tracer = tracer;
        this.metadata = metadata;
        this.maxTokens = maxTokens;
        this.summaryMaxTokens = summaryMaxTokens;
        this.captureContent = captureContent;
        this.parser = new LlmResponseParser(captureContent);
        this.imageDeliveryLimits = imageDeliveryLimits;
        this.retry = retry;
    }

    @Override
    public List<QuizCommand> generateQuizCommands(String modelId, QuizSourceDocument source, String query) {
        // 스팬 이름은 "<용도> <모델>" — 용도는 응답 스키마 이름(없으면 호출 종류). 한 단계 안의 여러 호출이 관측 화면 트리에서 구분된다
        Span span = tracer.spanBuilder("quizzes " + modelId).startSpan();
        metadata.tagWorkbench(span);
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
            return doGenerate(modelId, source, query, span);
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
        Span span = tracer.spanBuilder("summarize " + summaryModelId).startSpan();
        metadata.tagWorkbench(span);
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

    // PDF 전사(DEV-422·DEV-597) — 문서 URL(S3)의 PDF 를 문서 블록으로 첨부해 페이지별 {state, content} 구조화 출력을 받고,
    // 공용 파서가 전사됨 페이지만 구분자와 함께 이어 붙인 텍스트를 돌려준다(JSON 이 깨지면 content 추출 폴백).
    @Override
    public String transcribeDocument(String transcribeModelId, String documentUrl, String systemPrompt,
                                     String userPrompt, int maxOutputTokens) {
        return transcribe(transcribeModelId, documentUrl, systemPrompt, userPrompt, maxOutputTokens,
                LlmSchemas.TRANSCRIPTION_SCHEMA).text();
    }

    @Override
    public LlmResponseParser.TranscribedDocument transcribeDocumentPages(String transcribeModelId, String documentUrl,
                                                                        String systemPrompt, String userPrompt,
                                                                        int maxOutputTokens) {
        LlmResponseParser.ParsedTranscription parsed = transcribe(transcribeModelId, documentUrl, systemPrompt,
                userPrompt, maxOutputTokens, LlmSchemas.TRANSCRIPTION_PAGED_SCHEMA);
        return new LlmResponseParser.TranscribedDocument(parsed.pages(), parsed.pageCount());
    }

    private LlmResponseParser.ParsedTranscription transcribe(String transcribeModelId, String documentUrl,
                                                             String systemPrompt, String userPrompt,
                                                             int maxOutputTokens, String schemaJson) {
        Span span = tracer.spanBuilder("transcription " + transcribeModelId).startSpan();
        metadata.tagWorkbench(span);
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
                            .outputConfig(output -> output.textFormat(format -> format
                                    .type(OutputFormatType.JSON_SCHEMA)
                                    .structure(OutputFormatStructure.fromJsonSchema(schema -> schema
                                            .name("transcription")
                                            .description("PDF 페이지별 전사 상태와 내용")
                                            .schema(schemaJson)))))
                            .inferenceConfig(config -> config.maxTokens(maxOutputTokens)));
                } catch (AwsServiceException e) {
                    log.error("Bedrock 전사 호출 실패 [{} / HTTP {} / model={}]", awsErrorCode(e),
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
                log.warn("전사 출력이 상한에 잘림 [model={}, maxTokens={}, document={}]", transcribeModelId,
                        maxOutputTokens, extractFileName(documentUrl));
            }
            if (captureContent) {
                span.setAttribute("gen_ai.completion", text);
            }
            if (text.isEmpty()) {
                return LlmResponseParser.ParsedTranscription.empty();
            }
            LlmResponseParser.ParsedTranscription parsed = parser.parseTranscription(text, response.stopReasonAsString());
            tagTranscription(span, parsed);
            return parsed;
        } catch (RuntimeException e) {
            span.recordException(e);
            span.setStatus(StatusCode.ERROR);
            span.setAttribute("error.type", e.getClass().getSimpleName());
            throw e;
        } finally {
            span.end();
        }
    }

    // 전사 페이지 상태별 개수(DEV-597) — n 초과·판독 불가 비율은 로그 대신 스팬으로 관측한다
    private void tagTranscription(Span span, LlmResponseParser.ParsedTranscription parsed) {
        metadata.tag(span, "transcribe_page_count", parsed.pageCount());
        metadata.tag(span, "transcribe_unreadable_count", parsed.unreadableCount());
        metadata.tag(span, "transcribe_no_content_count", parsed.noContentCount());
        metadata.tag(span, "transcribe_empty_success_count", parsed.emptySuccessCount());
        metadata.tag(span, "transcribe_invalid_count", parsed.invalidCount());
        metadata.tag(span, "transcribe_fallback", String.valueOf(parsed.fallback()));
    }

    // 메모리 상 마크다운에서 v4와 동일 프롬프트·스키마로 생성. keywordInstruction이 null이면 v4와 동일한 통째 생성 프롬프트,
    // 있으면 v4 사용자 프롬프트 뒤에 덧붙인다 — 문항 수는 키워드 지시가 우선한다고 지시문에 명시.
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
        Span span = tracer.spanBuilder("quizzes " + generationModelId).startSpan();
        metadata.tagWorkbench(span);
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
            // 운영 클러스터 생성 경로 — 통째 생성과 같은 재시도(DEV-596). 호출+파싱 단위로 다시 부르고 문서 준비는 반복하지 않는다
            return retry.run("generate", () -> {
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
                                            .schema(LlmSchemas.QUIZZES_SCHEMA)))))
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

    // 세그먼트 중요도 평가 (DEV-442) — 문항 수 배분은 코드가 가중치로 산출한다.
    @Override
    public List<SegmentImportance> rateSegments(String generationModelId, String systemPrompt, String userPrompt,
                                                int segmentCount) {
        Span span = tracer.spanBuilder("importance " + generationModelId).startSpan();
        metadata.tagWorkbench(span);
        try (Scope ignored = span.makeCurrent()) {
            span.setAttribute("gen_ai.system", "aws.bedrock");
            metadata.tagDefaults(span);
            span.setAttribute("gen_ai.operation.name", "chat");
            span.setAttribute("gen_ai.request.model", generationModelId);
            span.setAttribute("gen_ai.request.max_tokens", maxTokens);
            if (captureContent) {
                span.setAttribute("gen_ai.prompt", systemPrompt + "\n\n" + userPrompt);
            }
            // OpenAI 와 같은 작업 이름(rate_segments)으로 재시도한다 (DEV-596)
            return retry.run("rate_segments", () -> {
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
                                            .schema(LlmSchemas.IMPORTANCE_SCHEMA)))))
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
        return parser.parseImportance(json, segmentCount, response.stopReasonAsString());
    }

    // 클러스터 실험(DEV-417) — 문서 전문 1회 호출로 학습 목표·개념 목록을 JSON 스키마로 강제 추출.
    @Override
    public ConceptExtraction extractConcepts(String generationModelId, String systemPrompt, String userPrompt) {
        Span span = tracer.spanBuilder("concepts " + generationModelId).startSpan();
        metadata.tagWorkbench(span);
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
                                            .schema(LlmSchemas.CONCEPT_SCHEMA)))))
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

    // 워크벤치 개념 단위 실험 — 호출자가 고른 JSON 스키마로 강제한 응답 본문을 그대로 돌려준다(파싱은 호출자).
    // 다른 구조화 호출과 달리 출력 상한을 호출별로 받는다 — 문항 수가 개념 수 × 3 으로 커질 수 있어 전역 maxTokens 에 묶지 않는다.
    @Override
    public String completeStructured(String modelId, String systemPrompt, String userPrompt, String schemaName,
                                     String schemaJson, int maxOutputTokens) {
        Span span = tracer.spanBuilder(schemaName + " " + modelId).startSpan();
        metadata.tagWorkbench(span);
        try (Scope ignored = span.makeCurrent()) {
            span.setAttribute("gen_ai.system", "aws.bedrock");
            metadata.tagDefaults(span);
            span.setAttribute("gen_ai.operation.name", "chat");
            span.setAttribute("gen_ai.request.model", modelId);
            span.setAttribute("gen_ai.request.max_tokens", maxOutputTokens);
            if (captureContent) {
                span.setAttribute("gen_ai.prompt", systemPrompt + "\n\n" + userPrompt);
            }
            return retry.run("complete_structured", () -> {
                ConverseResponse response;
                try {
                    response = bedrockClient.converse(request -> request
                            .modelId(modelId)
                            .system(SystemContentBlock.fromText(systemPrompt))
                            .messages(Message.builder()
                                    .role(ConversationRole.USER)
                                    .content(ContentBlock.fromText(userPrompt))
                                    .build())
                            .outputConfig(output -> output.textFormat(format -> format
                                    .type(OutputFormatType.JSON_SCHEMA)
                                    .structure(OutputFormatStructure.fromJsonSchema(schema -> schema
                                            .name(schemaName)
                                            .description("구조화 응답: " + schemaName)
                                            .schema(schemaJson)))))
                            .inferenceConfig(config -> config.maxTokens(maxOutputTokens)));
                } catch (AwsServiceException e) {
                    log.error("Bedrock 구조화 호출 실패 [schema={}, {} / HTTP {}]", schemaName, awsErrorCode(e),
                            e.statusCode(), e);
                    throw new BedrockApiException(awsErrorCode(e), e.statusCode(), e);
                } catch (SdkClientException e) {
                    log.error("Bedrock 연결 실패: {}", e.getMessage(), e);
                    throw new BedrockApiException(e);
                }
                tagUsage(span, response, modelId);
                String json = response.output().message().content().stream()
                        .map(ContentBlock::text)
                        .filter(text -> text != null && !text.isBlank())
                        .findFirst()
                        .orElseThrow(() -> new QuizJsonParseException(response.stopReasonAsString(), null));
                if (captureContent) {
                    span.setAttribute("gen_ai.completion", json);
                }
                return json;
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
        Span span = tracer.spanBuilder("folder_title " + titleModelId).startSpan();
        metadata.tagWorkbench(span);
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
                                            .schema(LlmSchemas.FOLDER_TITLE_SCHEMA)))))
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
        return parser.parseFolderTitle(json, response.stopReasonAsString());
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
        return parser.parseConcepts(json, response.stopReasonAsString());
    }

    private List<QuizCommand> doGenerate(String modelId, QuizSourceDocument source, String query, Span span) {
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
        List<QuizSourceImage> attachable = QuizSourceSupport.attachable(source);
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
                                        .schema(LlmSchemas.QUIZZES_SCHEMA)))))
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
            tagUsage(span, response, modelId);
            return extractQuizCommands(response, span);
        });
    }

    // MiB 환산(3.75MB 상한 표기와 동일 기준), 소수 3자리 반올림 — LangSmith 표시용
    private static double toMegabytes(long bytes) {
        return Math.round(bytes / 1_048_576.0 * 1000.0) / 1000.0;
    }

    private static long elapsedMs(long startNanos) {
        return (System.nanoTime() - startNanos) / 1_000_000;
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

    private static void requireNonEmptyDocument(byte[] documentBytes, DocumentFormat format) {
        QuizSourceSupport.requireNonEmpty(documentBytes, QuizSourceSupport.SourceFormat.valueOf(format.name()));
    }

    private static byte[] markImageReferences(byte[] documentBytes, List<QuizSourceImage> images,
                                              List<QuizSourceImage> attached) {
        return QuizSourceSupport.markImageReferences(documentBytes, images, attached);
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

    // 문서 형식 판정은 벤더 공통(QuizSourceSupport) — doc·docx는 Bedrock이 서버에서 텍스트로 변환해 모델에 넘긴다(DEV-475).
    private static DocumentFormat inferFormat(String documentUrl) {
        return DocumentFormat.valueOf(QuizSourceSupport.formatOf(documentUrl).name());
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

        LlmResponseParser.ParsedQuizzes parsed = parser.parseQuizzes(json, stopReason);
        metadata.tag(span, "quiz_count", parsed.quizzes().size());
        metadata.tag(span, "quiz_dropped_count", parsed.droppedCount());
        metadata.tag(span, "quiz_premise_flagged_count", parsed.premiseFlaggedCount());
        return parsed.quizzes();
    }
}
