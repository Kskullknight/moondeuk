package kr.moondeuk.api.review.generation.infrastructure.ai.openai;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.api.trace.Tracer;
import io.opentelemetry.context.Scope;
import kr.moondeuk.api.review.generation.application.dto.ConceptExtraction;
import kr.moondeuk.api.review.generation.application.dto.SegmentImportance;
import kr.moondeuk.api.review.generation.exception.EmptyQuizSourceException;
import kr.moondeuk.api.review.generation.exception.OpenAiApiException;
import kr.moondeuk.api.review.generation.exception.QuizJsonParseException;
import kr.moondeuk.api.review.generation.infrastructure.S3.S3ContentReader;
import kr.moondeuk.api.review.generation.infrastructure.S3.S3DocumentUrlSigner;
import kr.moondeuk.api.review.generation.infrastructure.ai.GenerationRetry;
import kr.moondeuk.api.review.generation.infrastructure.ai.RetryAfterHeader;
import kr.moondeuk.api.review.generation.infrastructure.ai.LlmClient;
import kr.moondeuk.api.review.generation.infrastructure.ai.LlmResponseParser;
import kr.moondeuk.api.review.generation.infrastructure.ai.LlmSchemas;
import kr.moondeuk.api.review.generation.infrastructure.ai.LlmSpanMetadata;
import kr.moondeuk.api.review.generation.infrastructure.ai.QuizPromptProvider;
import kr.moondeuk.api.review.generation.infrastructure.ai.QuizSourceDocument;
import kr.moondeuk.api.review.generation.infrastructure.ai.QuizSourceSupport;
import kr.moondeuk.api.review.generation.infrastructure.ai.QuizSourceImage;
import kr.moondeuk.api.content.domain.ImageDeliveryLimits;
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
import java.util.Base64;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.Function;

/**
 * OpenAI Responses API 로 LlmClient 의 모든 호출(통째 생성·요약·마크다운 생성·중요도·개념 추출·PDF 텍스트 변환·폴더 제목)을 수행한다.
 * 워크벤치와 운영 경로가 같이 쓴다 — 운영은 CLUSTER_GENERATION_MODEL_ID·PDF_TRANSCRIBE_MODEL_ID·FOLDER_TITLE_MODEL_ID 가
 * "openai:" 면 RoutingLlmClient 가 여기로 보낸다(DEV-590·DEV-596).
 *
 * 모델 ID 는 RoutingLlmClient 가 접두사 "openai:" 로 분기한 뒤 그대로 넘기며, 여기서 접두사를 떼고 보낸다.
 * 구조화 출력은 strict json_schema 로 Bedrock 과 같은 스키마(LlmSchemas)를 쓰고 파싱은 공용 LlmResponseParser 가 한다.
 * 문서는 input_file(base64, PDF 전사 조각은 S3 서명 URL 의 file_url), 노션 이미지는 input_image 로 첨부한다. 형식 판정·빈 문서·이미지 참조 규칙은 Bedrock 과 공유(QuizSourceSupport).
 * 재시도는 GenerationRetry(스로틀·5xx·연결 오류·JSON 파싱 실패, 절단·타임아웃 제외)가 한 번의 호출+파싱 단위로 한다 — Bedrock 과 같은 규칙.
 * 동시성은 호출측 LlmConcurrencyLimiter 게이트를 그대로 공유한다.
 * Jackson 2 로 요청을 직렬화하고 응답을 String 으로 받아 직접 파싱한다 — RestClient 컨버터(Jackson 3)와 분리(LangfuseCostSource 와 동일).
 */
@Slf4j
@Component
public class OpenAiLlmClient implements LlmClient {

    public static final String MODEL_PREFIX = "openai:";

    // 폴더 제목 출력 상한 — reasoning 토큰이 상한에 포함되므로 Bedrock(256)보다 넉넉히 (DEV-596)
    static final int FOLDER_TITLE_MAX_OUTPUT_TOKENS = 2048;

    private final RestClient restClient;
    private final OpenAiProperties properties;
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

    public OpenAiLlmClient(@Qualifier("openAiRestClient") RestClient restClient,
                           OpenAiProperties properties,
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

    // "openai:gpt-6.1-sol" → "gpt-6.1-sol". 와이어·스팬 모델명(Langfuse 가격 매칭)에 쓴다
    static String bareModelId(String modelId) {
        return modelId != null && modelId.startsWith(MODEL_PREFIX) ? modelId.substring(MODEL_PREFIX.length()) : modelId;
    }

    @Override
    public String summarize(String modelId, String systemPrompt, String userPrompt, int maxOutputTokens) {
        return call("summarize", modelId, systemPrompt, userPrompt, List.of(), maxOutputTokens, null, null,
                reason -> new OpenAiApiException("EMPTY_SUMMARY", 200, null),
                (text, finishReason, span) -> {
                    // 상한에 잘린 요약은 마지막 완결 줄까지만 남긴다 — 문장 중간에 끊긴 꼬리가 임베딩·배분에 들어가지 않도록 (Bedrock 과 동일)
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
        // Bedrock 의 문서-먼저 블록 순서와 같게: 자료 → 생성 지시 → (있으면) 문항 수·키워드 지시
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

    // 워크벤치 개념 단위 실험 — 스키마를 호출자가 고르는 구조화 응답. 응답 JSON 본문을 그대로 돌려주고 파싱은 호출자 몫.
    @Override
    public String completeStructured(String modelId, String systemPrompt, String userPrompt, String schemaName,
                                     String schemaJson, int maxOutputTokens) {
        return call("complete_structured", modelId, systemPrompt, userPrompt, List.of(), maxOutputTokens, schemaName,
                schemaJson, reason -> new QuizJsonParseException(reason, null), (text, finishReason, span) -> text);
    }

    // 통째 생성(WHOLE_FILE·PDF 슬라이스, DEV-596) — Bedrock 과 같은 준비 규칙(QuizSourceSupport)·문서→이미지→지시문 순서.
    // md·txt 는 본문을 텍스트로, pdf·doc·docx 는 input_file 로 첨부한다(doc·docx 는 gpt-6-luna 실호출로 읽힘 확인, 2026-10-02).
    // 노션 이미지는 앞에서부터 상한(ImageDeliveryLimits.maxCount)까지 input_image 로 붙이고 본문의 S3 URL 은 첨부 번호로 바꾼다.
    // 문서·이미지 다운로드는 재시도 밖에서 한 번만 한다.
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
            // 우리 S3 에서의 다운로드 실패는 인프라 결함 — 건너뛰지 않고 예외로 올린다(Bedrock 과 같다)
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

    // 폴더 제목(DEV-567, DEV-596) — Bedrock 과 같은 스키마·파서. 출력 상한은 reasoning 토큰이 포함되므로 Bedrock(256)보다 넉넉히
    @Override
    public String generateFolderTitle(String modelId, String systemPrompt, String userPrompt) {
        return call("folder_title", modelId, systemPrompt, userPrompt, List.of(), FOLDER_TITLE_MAX_OUTPUT_TOKENS,
                "folder_title", LlmSchemas.FOLDER_TITLE_SCHEMA, reason -> new QuizJsonParseException(reason, null),
                (text, finishReason, span) -> parser.parseFolderTitle(text, finishReason));
    }

    // 서명 URL 첨부 — filename 은 싣지 않는다(file_url 만으로 200 실측, 2026-11-05)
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

    // PDF 전사(DEV-422·DEV-597) — S3 슬라이스 PDF 를 input_file(base64 data URL)로 첨부하고 전사 스키마(strict json_schema)로 받는다.
    // 텍스트가 없으면 빈 문자열, 상한에 잘려 JSON 이 깨지면 공용 파서의 content 추출 폴백 — Bedrock 과 같은 계약.
    // 첨부 바이트는 호출자(PdfTranscriptionService)가 슬라이스 상한으로 제한한다.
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
        // 서명 URL 이면 OpenAI 가 S3 에서 직접 받는다 — 힙에 조각 바이트·base64·요청 JSON 을 올리지 않는다(2026-11-05).
        // 서명은 호출자가 LLM 퍼밋을 쥔 뒤라 리미터 대기로 만료되지 않는다. 꺼져 있으면 기존 base64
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

    // 응답 텍스트·종료 사유를 결과로 바꾼다 — 스팬이 살아 있는 동안 불려 결과 태그(quiz_count 등)·파싱 예외가 스팬에 남는다
    @FunctionalInterface
    private interface CompletionHandler<T> {
        T handle(String text, String finishReason, Span span);
    }

    // Responses API 호출 — schemaName 이 null 이면 평문, 아니면 strict json_schema. parts(input_file·input_image·자료 input_text)가
    // 있으면 user 메시지 content 가 [parts..., input_text(지시문)] 배열이 된다. 텍스트가 없으면 onNoText(종료 사유) 예외(스팬 ERROR), onNoText 가 null 이면 빈 문자열.
    // 종료 사유를 예외에 싣는 이유: reasoning 이 출력 상한을 다 써 message 없이 끝난 응답(max_output_tokens)은 GenerationRetry 가 절단으로 보고
    // 재시도하지 않아야 한다 — Bedrock 이 stopReason 을 싣는 것과 같다(DEV-590).
    // operation 은 재시도 계측(quiz.generation.retried{operation}) 이름 — Bedrock 과 같은 값(summarize·generate·extract_concepts·transcribe)을 쓴다.
    private <T> T call(String operation, String modelId, String systemPrompt, String userPrompt, List<JsonNode> parts,
                       int maxOutputTokens, String schemaName, String schema, Function<String, RuntimeException> onNoText,
                       CompletionHandler<T> handler) {
        if (!properties.isConfigured()) {
            throw new IllegalStateException(
                    "app.ai.openai.api-key(OPENAI_API_KEY)가 설정되지 않아 openai: 모델을 쓸 수 없습니다");
        }
        String model = bareModelId(modelId);
        // 스팬 이름은 "<용도> <모델>" — 구조화 호출은 스키마 이름, 그 밖엔 호출 종류. 한 단계 안의 여러 호출이 트리에서 구분된다
        Span span = tracer.spanBuilder((schemaName != null ? schemaName : operation) + " " + model).startSpan();
        metadata.tagWorkbench(span);
        try (Scope ignored = span.makeCurrent()) {
            span.setAttribute("gen_ai.system", "openai");
            metadata.tagDefaults(span);
            metadata.tag(span, "ls_provider", "openai");  // LangSmith 기본 태그(amazon_bedrock) 덮어쓰기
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
            if (e instanceof OpenAiApiException api && api.statusCode() > 0) {
                metadata.tag(span, "http_status", api.statusCode());
            }
            throw e;
        } finally {
            span.end();
        }
    }

    // 한 번의 호출 + 파싱 — GenerationRetry 가 이 단위를 다시 부른다. 스팬은 바깥에서 열려 있어 재시도가 같은 스팬에 남는다
    private <T> T once(Span span, String model, String body, Function<String, RuntimeException> onNoText,
                       CompletionHandler<T> handler) {
        long start = System.nanoTime();
        JsonNode response = post(body);
        metadata.tag(span, "openai_ms", (System.nanoTime() - start) / 1_000_000);
        String finishReason = finishReason(response);
        tagUsage(span, response, model, finishReason);
        String text = outputText(response);
        if (text == null) {
            if (onNoText != null) {
                log.error("OpenAI 응답에 텍스트가 없습니다 [model={}, 종료 사유: {}]", model, finishReason);
                throw onNoText.apply(finishReason);
            }
            log.warn("OpenAI 응답에 텍스트가 없어 빈 문자열로 처리 [model={}, 종료 사유: {}]", model, finishReason);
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
                // 자료-먼저 순서(문서 → 이미지 → 지시문) — Bedrock 의 문서 블록 → 이미지 → 텍스트 순서와 같다
                ArrayNode content = user.putArray("content");
                parts.forEach(content::add);
                content.addObject().put("type", "input_text").put("text", userPrompt);
            }
            root.put("max_output_tokens", maxOutputTokens);
            // 학습 자료(입력)·응답이 OpenAI 쪽에 보관되지 않도록 — Responses API 기본값(store=true, 30일)을 끈다
            root.put("store", false);
            if (properties.reasoningEffort() != null) {
                root.putObject("reasoning").put("effort", properties.reasoningEffort());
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
            throw new IllegalStateException("OpenAI 요청 본문 직렬화 실패", e);
        }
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
                        // 429 의 Retry-After 를 예외에 실어 GenerationRetry 가 그만큼 기다리게 한다(DEV-610)
                        Duration retryAfter = RetryAfterHeader.parse(
                                response.getHeaders().getFirst(HttpHeaders.RETRY_AFTER), Instant.now());
                        // 상세 message 는 로그로만 — 예외 메시지(클라이언트 노출)에는 코드·상태만
                        log.error("OpenAI 호출 실패 [HTTP {}{}]: {}", status,
                                retryAfter == null ? "" : ", Retry-After " + retryAfter.toMillis() + "ms", errorBody);
                        throw new OpenAiApiException(errorCode(errorBody, status), status, retryAfter, null);
                    })
                    .body(String.class);
        } catch (ResourceAccessException e) {
            log.error("OpenAI 연결 실패: {}", e.getMessage(), e);
            throw new OpenAiApiException(e);
        } catch (OpenAiApiException e) {
            throw e;
        } catch (RestClientException e) {
            log.error("OpenAI 호출 실패: {}", e.getMessage(), e);
            throw new OpenAiApiException(e);
        }
        try {
            return objectMapper.readTree(raw == null ? "{}" : raw);
        } catch (IOException e) {
            throw new OpenAiApiException("INVALID_JSON", 200, e);
        }
    }

    // {"error": {"code": "...", "type": "..."}} — code 가 없으면 type, 둘 다 없으면 HTTP_<status>
    private String errorCode(String errorBody, int status) {
        try {
            JsonNode error = objectMapper.readTree(errorBody).path("error");
            String code = error.path("code").asText(null);
            if (code != null && !code.isBlank()) {
                return code;
            }
            String type = error.path("type").asText(null);
            return type != null && !type.isBlank() ? type : "HTTP_" + status;
        } catch (IOException e) {
            return "HTTP_" + status;
        }
    }

    // completed → "completed", incomplete → incomplete_details.reason(예: max_output_tokens), 그 외 상태 원문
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
        log.info("OpenAI 토큰 사용량 [model={}]: input={}, output={}(reasoning {}), total={}, finish={}",
                model, input, output, reasoning, total, finishReason);
    }
}
