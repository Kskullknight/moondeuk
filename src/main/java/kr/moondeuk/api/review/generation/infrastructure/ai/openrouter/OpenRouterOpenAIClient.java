package kr.moondeuk.api.review.generation.infrastructure.ai.openrouter;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.api.trace.Tracer;
import io.opentelemetry.context.Scope;
import kr.moondeuk.api.content.domain.ImageDeliveryLimits;
import kr.moondeuk.api.review.generation.application.dto.ConceptExtraction;
import kr.moondeuk.api.review.generation.application.dto.SegmentImportance;
import kr.moondeuk.api.review.generation.exception.EmptyQuizSourceException;
import kr.moondeuk.api.review.generation.exception.OpenRouterApiException;
import kr.moondeuk.api.review.generation.exception.QuizJsonParseException;
import kr.moondeuk.api.review.generation.infrastructure.S3.S3ContentReader;
import kr.moondeuk.api.review.generation.infrastructure.S3.S3DocumentUrlSigner;
import kr.moondeuk.api.review.generation.infrastructure.ai.GenerationRetry;
import kr.moondeuk.api.review.generation.infrastructure.ai.LlmClient;
import kr.moondeuk.api.review.generation.infrastructure.ai.LlmResponseParser;
import kr.moondeuk.api.review.generation.infrastructure.ai.LlmSchemas;
import kr.moondeuk.api.review.generation.infrastructure.ai.LlmSpanMetadata;
import kr.moondeuk.api.review.generation.infrastructure.ai.QuizPromptProvider;
import kr.moondeuk.api.review.generation.infrastructure.ai.QuizSourceDocument;
import kr.moondeuk.api.review.generation.infrastructure.ai.QuizSourceImage;
import kr.moondeuk.api.review.generation.infrastructure.ai.QuizSourceSupport;
import kr.moondeuk.api.review.generation.infrastructure.ai.RetryAfterHeader;
import kr.moondeuk.api.review.quiz.domain.QuizCommand;
import kr.moondeuk.api.review.quiz.exception.NoValidQuizException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import java.io.IOException;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Optional;
import java.util.function.Function;

/**
 * OpenRouter Responses API(/api/v1/responses)로 LlmClient 의 모든 호출(통째 생성·요약·마크다운 생성·중요도·개념 추출·PDF 텍스트 변환·폴더 제목)을
 * 수행한다 (DEV-700). 운영은 CLUSTER_GENERATION_MODEL_ID·PDF_TRANSCRIBE_MODEL_ID·FOLDER_TITLE_MODEL_ID 가 "openrouter:" 면
 * RoutingLlmClient 가 여기로 보낸다. 회전 판정(OpenAI Decisions)은 대상이 아니다 — OpenAiDecisionClient 가 OpenAI 를 직접 부른다.
 *
 * OpenAiLlmClient(OpenAI 직접 호출)의 복제본이다. 요청·응답 모양은 OpenAI Responses 와 같고 다음만 다르다:
 *  - 모델 ID 는 접두사 "openrouter:" 를 벗긴 OpenRouter 원 ID(예: openai/gpt-6-luna)를 그대로 보낸다.
 *  - provider.only·allow_fallbacks 로 업스트림(실제로 서빙하는 쪽)을 고정한다 — 기본 OpenAI 하나, 폴백 없음.
 *    (Amazon Bedrock 엔드포인트는 PDF 파일 입력을 받지 않아 전사가 404 — 2026-11-09 실호출)
 *  - PDF 를 첨부하는 호출에는 plugins[file-parser].pdf.engine 을 실어 파서 엔진을 못 박는다(미지정 시 네이티브 불가면 mistral-ocr 로 조용히 폴백).
 *  - store 는 싣지 않는다(OpenRouter 는 상태 없는 API — store:true 는 400).
 *  - 고정 업스트림(upstream_pinned)·응답 id(openrouter_generation_id)·model·usage.cost 를 태그로 남긴다. 실제 업스트림 이름은 Responses 응답에
 *    없어 generation id 로 GET /generation?id= 에서 나중에 조회한다(비동기, 수십 초 뒤).
 * 두 클래스의 공용 추출은 OpenAI 직접 경로를 정리하는 후속 PR 에서 한다.
 */
@Slf4j
@Component
public class OpenRouterOpenAIClient implements LlmClient {

    public static final String MODEL_PREFIX = "openrouter:";

    // 폴더 제목 출력 상한 — reasoning 토큰이 상한에 포함되므로 Bedrock(256)보다 넉넉히 (OpenAI 와 같다)
    static final int FOLDER_TITLE_MAX_OUTPUT_TOKENS = 2048;

    private final RestClient restClient;
    private final OpenRouterProperties properties;
    private final QuizPromptProvider promptProvider;
    private final S3ContentReader s3ContentReader;
    private final S3DocumentUrlSigner documentUrlSigner;
    private final Tracer tracer;
    private final LlmSpanMetadata metadata;
    private final boolean captureContent;
    private final LlmResponseParser parser;
    private final GenerationRetry retry;
    private final ImageDeliveryLimits imageDeliveryLimits;
    private final ObjectMapper objectMapper = new ObjectMapper();

    public OpenRouterOpenAIClient(@Qualifier("openRouterRestClient") RestClient restClient,
                                  OpenRouterProperties properties,
                                  QuizPromptProvider promptProvider,
                                  S3ContentReader s3ContentReader,
                                  S3DocumentUrlSigner documentUrlSigner,
                                  Tracer tracer,
                                  LlmSpanMetadata metadata,
                                  @Value("${app.observability.genai.capture-content}") boolean captureContent,
                                  ImageDeliveryLimits imageDeliveryLimits,
                                  GenerationRetry retry) {
        this.restClient = restClient;
        this.properties = properties;
        this.promptProvider = promptProvider;
        this.s3ContentReader = s3ContentReader;
        this.documentUrlSigner = documentUrlSigner;
        this.tracer = tracer;
        this.metadata = metadata;
        this.captureContent = captureContent;
        this.parser = new LlmResponseParser(captureContent);
        this.retry = retry;
        this.imageDeliveryLimits = imageDeliveryLimits;
    }

    // "openrouter:openai/gpt-6-luna" → "openai/gpt-6-luna". 와이어·스팬 모델명에 쓴다
    static String bareModelId(String modelId) {
        return modelId != null && modelId.startsWith(MODEL_PREFIX) ? modelId.substring(MODEL_PREFIX.length()) : modelId;
    }

    @Override
    public String summarize(String modelId, String systemPrompt, String userPrompt, int maxOutputTokens) {
        return call("summarize", modelId, systemPrompt, userPrompt, List.of(), maxOutputTokens, null, null,
                reason -> new OpenRouterApiException("EMPTY_SUMMARY", 200, null),
                (text, finishReason, span) -> {
                    // 상한에 잘린 요약은 마지막 완결 줄까지만 남긴다 — 문장 중간에 끊긴 꼬리가 임베딩·배분에 들어가지 않도록
                    if ("max_output_tokens".equals(finishReason)) {
                        int lastLineBreak = text.lastIndexOf('\n');
                        if (lastLineBreak > 0) {
                            return text.substring(0, lastLineBreak).strip();
                        }
                    }
                    return text;
                });
    }

    @Override
    public List<QuizCommand> generateQuizCommandsFromMarkdown(String generationModelId, String markdown,
                                                              String keywordInstruction) {
        if (markdown == null || markdown.isBlank()) {
            throw new EmptyQuizSourceException();
        }
        String userPrompt = markdown + "\n\n" + promptProvider.userPrompt("")
                + (keywordInstruction != null ? "\n\n" + keywordInstruction : "");
        return call("generate", generationModelId, promptProvider.systemPrompt(), userPrompt, List.of(),
                properties.maxOutputTokens(), "quizzes", LlmSchemas.QUIZZES_SCHEMA, reason -> new NoValidQuizException(),
                this::parseQuizzes);
    }

    private List<QuizCommand> parseQuizzes(String text, String finishReason, Span span) {
        LlmResponseParser.ParsedQuizzes parsed = parser.parseQuizzes(text, finishReason);
        metadata.tag(span, "quiz_count", parsed.quizzes().size());
        metadata.tag(span, "quiz_dropped_count", parsed.droppedCount());
        metadata.tag(span, "quiz_premise_flagged_count", parsed.premiseFlaggedCount());
        return parsed.quizzes();
    }

    @Override
    public List<SegmentImportance> rateSegments(String generationModelId, String systemPrompt, String userPrompt,
                                                int segmentCount) {
        return call("rate_segments", generationModelId, systemPrompt, userPrompt, List.of(), properties.maxOutputTokens(),
                "importance", LlmSchemas.IMPORTANCE_SCHEMA, reason -> new QuizJsonParseException(reason, null),
                (text, finishReason, span) -> parser.parseImportance(text, segmentCount, finishReason));
    }

    @Override
    public ConceptExtraction extractConcepts(String generationModelId, String systemPrompt, String userPrompt) {
        return call("extract_concepts", generationModelId, systemPrompt, userPrompt, List.of(), properties.maxOutputTokens(),
                "concepts", LlmSchemas.CONCEPT_SCHEMA, reason -> new QuizJsonParseException(reason, null),
                (text, finishReason, span) -> parser.parseConcepts(text, finishReason));
    }

    @Override
    public String completeStructured(String modelId, String systemPrompt, String userPrompt, String schemaName,
                                     String schemaJson, int maxOutputTokens) {
        return call("complete_structured", modelId, systemPrompt, userPrompt, List.of(), maxOutputTokens, schemaName,
                schemaJson, reason -> new QuizJsonParseException(reason, null), (text, finishReason, span) -> text);
    }

    // 통째 생성(WHOLE_FILE·PDF 슬라이스) — Bedrock·OpenAI 와 같은 준비 규칙(QuizSourceSupport)·문서→이미지→지시문 순서.
    @Override
    public List<QuizCommand> generateQuizCommands(String modelId, QuizSourceDocument source, String query) {
        String documentUrl = source.documentUrl();
        QuizSourceSupport.SourceFormat format = QuizSourceSupport.formatOf(documentUrl);
        byte[] documentBytes = s3ContentReader.download(documentUrl);
        QuizSourceSupport.requireNonEmpty(documentBytes, format);
        List<QuizSourceImage> attachable = QuizSourceSupport.attachable(source);
        List<QuizSourceImage> attached = attachable.stream().limit(imageDeliveryLimits.maxCount()).toList();
        if (attachable.size() > attached.size()) {
            log.warn("이미지 개수 상한 절단: 첨부 가능 {}장 중 앞 {}장만 첨부 [document={}]",
                    attachable.size(), attached.size(), extractFileName(documentUrl));
        }
        List<JsonNode> parts = new ArrayList<>();
        if (format.isText()) {
            byte[] marked = QuizSourceSupport.markImageReferences(documentBytes, source.images(), attached);
            parts.add(objectMapper.createObjectNode().put("type", "input_text")
                    .put("text", new String(marked, StandardCharsets.UTF_8)));
        } else {
            parts.add(inputFile(extractFileName(documentUrl), format.mimeType(), documentBytes));
        }
        for (QuizSourceImage image : attached) {
            parts.add(objectMapper.createObjectNode().put("type", "input_image")
                    .put("image_url", "data:" + QuizSourceSupport.imageMimeType(image.type()) + ";base64,"
                            + Base64.getEncoder().encodeToString(s3ContentReader.download(image.url()))));
        }
        String fileName = extractFileName(documentUrl);
        int imageTruncated = attachable.size() - attached.size();
        return call("generate", modelId, promptProvider.systemPrompt(), promptProvider.userPrompt(query), parts,
                properties.maxOutputTokens(), "quizzes", LlmSchemas.QUIZZES_SCHEMA, reason -> new NoValidQuizException(),
                (text, finishReason, span) -> {
                    metadata.tag(span, "document_name", fileName);
                    metadata.tag(span, "document_format", format.name());
                    metadata.tag(span, "document_size_bytes", documentBytes.length);
                    metadata.tag(span, "image_count", source.images().size());
                    metadata.tag(span, "image_attached_count", attached.size());
                    metadata.tag(span, "image_truncated_count", imageTruncated);
                    return parseQuizzes(text, finishReason, span);
                });
    }

    @Override
    public String generateFolderTitle(String modelId, String systemPrompt, String userPrompt) {
        return call("folder_title", modelId, systemPrompt, userPrompt, List.of(), FOLDER_TITLE_MAX_OUTPUT_TOKENS,
                "folder_title", LlmSchemas.FOLDER_TITLE_SCHEMA, reason -> new QuizJsonParseException(reason, null),
                (text, finishReason, span) -> parser.parseFolderTitle(text, finishReason));
    }

    // 서명 URL 첨부 — OpenRouter 가 S3 에서 내려받아 업스트림에 넘긴다(file_url 은 모든 파서 엔진에서 동작, 문서 확인)
    private ObjectNode inputFileUrl(String url) {
        ObjectNode file = objectMapper.createObjectNode();
        file.put("type", "input_file");
        file.put("file_url", url);
        return file;
    }

    private ObjectNode inputFile(String fileName, String mimeType, byte[] bytes) {
        ObjectNode file = objectMapper.createObjectNode();
        file.put("type", "input_file");
        file.put("filename", fileName);
        file.put("file_data", "data:" + mimeType + ";base64," + Base64.getEncoder().encodeToString(bytes));
        return file;
    }

    @Override
    public String transcribeDocument(String modelId, String documentUrl, String systemPrompt, String userPrompt,
                                     int maxOutputTokens) {
        return transcribe(modelId, documentUrl, systemPrompt, userPrompt, maxOutputTokens,
                LlmSchemas.TRANSCRIPTION_SCHEMA).text();
    }

    @Override
    public LlmResponseParser.TranscribedDocument transcribeDocumentPages(String modelId, String documentUrl,
                                                                        String systemPrompt, String userPrompt,
                                                                        int maxOutputTokens) {
        LlmResponseParser.ParsedTranscription parsed = transcribe(modelId, documentUrl, systemPrompt, userPrompt,
                maxOutputTokens, LlmSchemas.TRANSCRIPTION_PAGED_SCHEMA);
        return new LlmResponseParser.TranscribedDocument(parsed.pages(), parsed.pageCount());
    }

    private LlmResponseParser.ParsedTranscription transcribe(String modelId, String documentUrl, String systemPrompt,
                                                             String userPrompt, int maxOutputTokens, String schema) {
        String fileName = extractFileName(documentUrl);
        // 서명 URL 이면 OpenRouter 가 S3 에서 직접 받는다 — 힙에 조각 바이트·base64·요청 JSON 을 올리지 않는다. 꺼져 있으면 base64
        Optional<String> signedUrl = documentUrlSigner.presignGet(documentUrl);
        ObjectNode attachment;
        long documentSizeBytes;
        if (signedUrl.isPresent()) {
            attachment = inputFileUrl(signedUrl.get());
            documentSizeBytes = -1;
        } else {
            byte[] documentBytes = s3ContentReader.download(documentUrl);
            attachment = inputFile(fileName, QuizSourceSupport.SourceFormat.PDF.mimeType(), documentBytes);
            documentSizeBytes = documentBytes.length;
        }
        String delivery = signedUrl.isPresent() ? "url" : "base64";
        return call("transcribe", modelId, systemPrompt, userPrompt, List.of(attachment), maxOutputTokens,
                "transcription", schema, null,
                (text, finishReason, span) -> {
                    metadata.tag(span, "document_name", fileName);
                    metadata.tag(span, "document_delivery", delivery);
                    if (documentSizeBytes >= 0) {
                        metadata.tag(span, "document_size_bytes", documentSizeBytes);
                    }
                    if ("max_output_tokens".equals(finishReason)) {
                        log.warn("전사 출력이 상한에 잘림 [model={}, maxTokens={}, document={}]",
                                bareModelId(modelId), maxOutputTokens, fileName);
                    }
                    if (text.isEmpty()) {
                        return LlmResponseParser.ParsedTranscription.empty();
                    }
                    LlmResponseParser.ParsedTranscription parsed = parser.parseTranscription(text, finishReason);
                    metadata.tag(span, "transcribe_page_count", parsed.pageCount());
                    metadata.tag(span, "transcribe_unreadable_count", parsed.unreadableCount());
                    metadata.tag(span, "transcribe_no_content_count", parsed.noContentCount());
                    metadata.tag(span, "transcribe_empty_success_count", parsed.emptySuccessCount());
                    metadata.tag(span, "transcribe_invalid_count", parsed.invalidCount());
                    metadata.tag(span, "transcribe_fallback", String.valueOf(parsed.fallback()));
                    return parsed;
                });
    }

    private static String extractFileName(String documentUrl) {
        String path = documentUrl.split("[?#]")[0];
        return URLDecoder.decode(path.substring(path.lastIndexOf('/') + 1), StandardCharsets.UTF_8);
    }

    @FunctionalInterface
    private interface CompletionHandler<T> {
        T handle(String text, String finishReason, Span span);
    }

    // Responses API 호출 — OpenAiLlmClient.call 과 같은 흐름. schemaName 이 null 이면 평문, 아니면 strict json_schema.
    private <T> T call(String operation, String modelId, String systemPrompt, String userPrompt, List<JsonNode> parts,
                       int maxOutputTokens, String schemaName, String schema, Function<String, RuntimeException> onNoText,
                       CompletionHandler<T> handler) {
        if (!properties.isConfigured()) {
            throw new IllegalStateException(
                    "app.ai.openrouter.api-key(OPENROUTER_API_KEY)가 설정되지 않아 openrouter: 모델을 쓸 수 없습니다");
        }
        String model = bareModelId(modelId);
        // 스팬 이름은 "<용도> <모델>" — 구조화 호출은 스키마 이름, 그 밖엔 호출 종류. 한 단계 안의 여러 호출이 트리에서 구분된다
        Span span = tracer.spanBuilder((schemaName != null ? schemaName : operation) + " " + model).startSpan();
        metadata.tagWorkbench(span);
        try (Scope ignored = span.makeCurrent()) {
            span.setAttribute("gen_ai.system", "openrouter");
            metadata.tagDefaults(span);
            metadata.tag(span, "ls_provider", "openrouter");  // LangSmith 기본 태그(amazon_bedrock) 덮어쓰기
            span.setAttribute("gen_ai.operation.name", "chat");
            span.setAttribute("gen_ai.request.model", model);
            span.setAttribute("gen_ai.request.max_tokens", maxOutputTokens);
            if (captureContent) {
                span.setAttribute("gen_ai.prompt", systemPrompt + "\n\n" + userPrompt);
            }
            String body = requestBody(model, systemPrompt, userPrompt, parts, maxOutputTokens, schemaName, schema);
            return retry.run(operation, () -> once(span, model, body, onNoText, handler));
        } catch (RuntimeException e) {
            span.recordException(e);
            span.setStatus(StatusCode.ERROR);
            span.setAttribute("error.type", e.getClass().getSimpleName());
            if (e instanceof OpenRouterApiException api && api.statusCode() > 0) {
                metadata.tag(span, "http_status", api.statusCode());
            }
            throw e;
        } finally {
            span.end();
        }
    }

    private <T> T once(Span span, String model, String body, Function<String, RuntimeException> onNoText,
                       CompletionHandler<T> handler) {
        long start = System.nanoTime();
        JsonNode response = post(body);
        metadata.tag(span, "openrouter_ms", (System.nanoTime() - start) / 1_000_000);
        String finishReason = finishReason(response);
        tagUsage(span, response, model, finishReason);
        String text = outputText(response);
        if (text == null) {
            if (onNoText != null) {
                log.error("OpenRouter 응답에 텍스트가 없습니다 [model={}, 종료 사유: {}]", model, finishReason);
                throw onNoText.apply(finishReason);
            }
            log.warn("OpenRouter 응답에 텍스트가 없어 빈 문자열로 처리 [model={}, 종료 사유: {}]", model, finishReason);
            text = "";
        }
        if (captureContent) {
            span.setAttribute("gen_ai.completion", text);
        }
        return handler.handle(text, finishReason, span);
    }

    private String requestBody(String model, String systemPrompt, String userPrompt, List<JsonNode> parts,
                               int maxOutputTokens, String schemaName, String schema) {
        try {
            ObjectNode root = objectMapper.createObjectNode();
            root.put("model", model);
            ArrayNode input = root.putArray("input");
            input.addObject().put("role", "system").put("content", systemPrompt);
            ObjectNode user = input.addObject().put("role", "user");
            if (parts.isEmpty()) {
                user.put("content", userPrompt);
            } else {
                // 자료-먼저 순서(문서 → 이미지 → 지시문)
                ArrayNode content = user.putArray("content");
                parts.forEach(content::add);
                content.addObject().put("type", "input_text").put("text", userPrompt);
            }
            root.put("max_output_tokens", maxOutputTokens);
            // store 는 싣지 않는다 — OpenRouter Responses 는 상태 없는 API 라 store:true 를 400 으로 거절한다
            if (properties.reasoningEffort() != null) {
                root.putObject("reasoning").put("effort", properties.reasoningEffort());
            }
            // 업스트림 고정 — 같은 모델이라도 업스트림(OpenAI·Azure·Bedrock)이 다르면 지연·지원 파라미터·데이터 정책이 다르다
            if (!properties.upstreamOnly().isEmpty()) {
                ObjectNode provider = root.putObject("provider");
                ArrayNode only = provider.putArray("only");
                properties.upstreamOnly().forEach(only::add);
                provider.put("allow_fallbacks", properties.allowFallbacks());
            }
            // PDF 를 첨부하는 호출만 파서 엔진을 못 박는다 — 비우면 OpenRouter 가 네이티브 불가 시 mistral-ocr 로 조용히 바꾼다
            if (properties.pdfEngine() != null && hasInputFile(parts)) {
                ObjectNode plugin = root.putArray("plugins").addObject();
                plugin.put("id", "file-parser");
                plugin.putObject("pdf").put("engine", properties.pdfEngine());
            }
            if (schemaName != null) {
                ObjectNode format = root.putObject("text").putObject("format");
                format.put("type", "json_schema");
                format.put("name", schemaName);
                format.put("strict", true);
                format.set("schema", objectMapper.readTree(schema));
            }
            return objectMapper.writeValueAsString(root);
        } catch (IOException e) {
            throw new IllegalStateException("OpenRouter 요청 본문 직렬화 실패", e);
        }
    }

    private static boolean hasInputFile(List<JsonNode> parts) {
        return parts.stream().anyMatch(part -> "input_file".equals(part.path("type").asText()));
    }

    private JsonNode post(String body) {
        String raw;
        try {
            raw = restClient.post()
                    .uri("/responses")
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + properties.apiKey())
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(body)
                    .retrieve()
                    .onStatus(HttpStatusCode::isError, (request, response) -> {
                        String errorBody = new String(response.getBody().readAllBytes(), StandardCharsets.UTF_8);
                        int status = response.getStatusCode().value();
                        Duration retryAfter = RetryAfterHeader.parse(
                                response.getHeaders().getFirst(HttpHeaders.RETRY_AFTER), Instant.now());
                        // 상세 message 는 로그로만 — 예외 메시지(클라이언트 노출)에는 코드·상태만
                        log.error("OpenRouter 호출 실패 [HTTP {}{}]: {}", status,
                                retryAfter == null ? "" : ", Retry-After " + retryAfter.toMillis() + "ms", errorBody);
                        throw new OpenRouterApiException(errorCode(errorBody, status), status, retryAfter, null);
                    })
                    .body(String.class);
        } catch (ResourceAccessException e) {
            log.error("OpenRouter 연결 실패: {}", e.getMessage(), e);
            throw new OpenRouterApiException(e);
        } catch (OpenRouterApiException e) {
            throw e;
        } catch (RestClientException e) {
            log.error("OpenRouter 호출 실패: {}", e.getMessage(), e);
            throw new OpenRouterApiException(e);
        }
        try {
            return objectMapper.readTree(raw == null ? "{}" : raw);
        } catch (IOException e) {
            throw new OpenRouterApiException("INVALID_JSON", 200, e);
        }
    }

    // OpenRouter 오류 본문 {"error": {"code": <숫자 상태>, "message": "...", "metadata": {...}}} — code 가 숫자라 문자열 코드가 없으면
    // 업스트림 오류 메타의 provider_name 을 덧붙여 어느 업스트림이 거절했는지 남긴다. 둘 다 없으면 HTTP_<status>
    private String errorCode(String errorBody, int status) {
        try {
            JsonNode error = objectMapper.readTree(errorBody).path("error");
            String code = error.path("code").isTextual() ? error.path("code").asText(null) : null;
            if (code != null && !code.isBlank()) {
                return code;
            }
            String provider = error.path("metadata").path("provider_name").asText(null);
            return provider != null && !provider.isBlank() ? "HTTP_" + status + "@" + provider : "HTTP_" + status;
        } catch (IOException e) {
            return "HTTP_" + status;
        }
    }

    private static String finishReason(JsonNode response) {
        String status = response.path("status").asText("unknown");
        if ("incomplete".equals(status)) {
            return response.path("incomplete_details").path("reason").asText("incomplete");
        }
        return status;
    }

    // output[type=message].content[type=output_text].text 첫 항목 — reasoning 항목은 건너뛴다
    private static String outputText(JsonNode response) {
        for (JsonNode item : response.path("output")) {
            if (!"message".equals(item.path("type").asText())) {
                continue;
            }
            for (JsonNode content : item.path("content")) {
                if ("output_text".equals(content.path("type").asText())) {
                    String text = content.path("text").asText(null);
                    if (text != null && !text.isBlank()) {
                        return text;
                    }
                }
            }
        }
        return null;
    }

    private void tagUsage(Span span, JsonNode response, String model, String finishReason) {
        span.setAttribute("gen_ai.response.finish_reasons", finishReason);
        // 고정한 업스트림(설정) — Responses 응답에는 업스트림 이름이 없고(2026-11-09 실측) GET /generation?id= 로만 비동기 조회되므로
        // 설정값과 generation id 를 남긴다. 응답에 provider 가 실려 오면(폴백 개방 시 대비) 그대로 upstream 으로 태그한다
        if (!properties.upstreamOnly().isEmpty()) {
            metadata.tag(span, "upstream_pinned", String.join(",", properties.upstreamOnly()));
        }
        String generationId = response.path("id").asText(null);
        if (generationId != null && !generationId.isBlank()) {
            metadata.tag(span, "openrouter_generation_id", generationId);
        }
        String upstream = response.path("provider").asText(null);
        if (upstream != null && !upstream.isBlank()) {
            metadata.tag(span, "upstream", upstream);
        }
        String upstreamModel = response.path("model").asText(null);
        if (upstreamModel != null && !upstreamModel.isBlank()) {
            metadata.tag(span, "upstream_model", upstreamModel);
        }
        JsonNode usage = response.path("usage");
        if (usage.isMissingNode() || usage.isNull()) {
            return;
        }
        long input = usage.path("input_tokens").asLong();
        long output = usage.path("output_tokens").asLong();
        long total = usage.path("total_tokens").asLong(input + output);
        long reasoning = usage.path("output_tokens_details").path("reasoning_tokens").asLong(0);
        span.setAttribute("gen_ai.usage.input_tokens", input);
        span.setAttribute("gen_ai.usage.output_tokens", output);
        span.setAttribute("gen_ai.usage.total_tokens", total);
        metadata.tag(span, "reasoning_tokens", reasoning);
        JsonNode cost = usage.path("cost");
        // 금액은 지수 표기 없는 문자열로 남긴다(1.23E-4 가 아니라 0.000123) — Langfuse 메타데이터에서 그대로 읽히도록
        String costText = cost.isNumber() ? cost.decimalValue().stripTrailingZeros().toPlainString() : null;
        if (costText != null) {
            metadata.tag(span, "upstream_cost_usd", costText);
        }
        log.info("OpenRouter 토큰 사용량 [model={}, upstream={}]: input={}, output={}(reasoning {}), total={}, cost={}, finish={}",
                model, upstream, input, output, reasoning, total, costText != null ? costText : "-", finishReason);
    }
}
