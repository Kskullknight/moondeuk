package kr.moondeuk.api.review.generation.infrastructure.ai.token;

import kr.moondeuk.api.review.generation.exception.TokenCountException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.retry.RetryException;
import org.springframework.core.retry.RetryListener;
import org.springframework.core.retry.RetryPolicy;
import org.springframework.core.retry.RetryState;
import org.springframework.core.retry.RetryTemplate;
import org.springframework.core.retry.Retryable;
import software.amazon.awssdk.awscore.exception.AwsServiceException;
import software.amazon.awssdk.core.exception.ApiCallAttemptTimeoutException;
import software.amazon.awssdk.core.exception.ApiCallTimeoutException;
import software.amazon.awssdk.core.exception.SdkClientException;
import software.amazon.awssdk.services.bedrockruntime.BedrockRuntimeClient;
import software.amazon.awssdk.services.bedrockruntime.model.ContentBlock;
import software.amazon.awssdk.services.bedrockruntime.model.ConverseTokensRequest;
import software.amazon.awssdk.services.bedrockruntime.model.CountTokensInput;
import software.amazon.awssdk.services.bedrockruntime.model.CountTokensRequest;
import software.amazon.awssdk.services.bedrockruntime.model.CountTokensResponse;
import software.amazon.awssdk.services.bedrockruntime.model.DocumentBlock;
import software.amazon.awssdk.services.bedrockruntime.model.Message;
import software.amazon.awssdk.services.bedrockruntime.model.ResourceNotFoundException;
import software.amazon.awssdk.services.bedrockruntime.model.ValidationException;

import java.io.InterruptedIOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

// Bedrock CountTokens API(텍스트) + 로컬 이미지 추정 하이브리드 adapter — 실패 시 로컬 근사로 자동 폴백하지 않는다.
// 사용 환경에는 converse와 별개로 bedrock:CountTokens IAM 권한이 필요하다.
// 메시지는 호출자 측에서 그대로 노출될 수 있으므로 AWS 상세 메시지는 담지 않는다(cause로만 보존).
public class BedrockConverseTokenCounter implements ConverseTokenCounter {

    private static final Logger log = LoggerFactory.getLogger(BedrockConverseTokenCounter.class);

    // Bedrock 크로스리전 inference profile의 지역 접두사 — CountTokens는 프로필 ID를 거부하므로
    // ("The provided model doesn't support counting tokens.", us-east-1 실측 2026-08-26)
    // 접두사를 벗긴 기반 모델 ID로 호출한다. 토큰 수는 라우팅 리전과 무관해 의미가 보존된다.
    // openai. 같은 제공자 접두사를 오인해 벗기지 않도록 알려진 지역 접두사만 나열한다.
    private static final java.util.Set<String> CROSS_REGION_PREFIXES =
            java.util.Set.of("us", "eu", "apac", "jp", "au", "ca", "us-gov", "global");

    // CountTokens 의 컨텍스트 한도 초과 거절 문구(prod 2026-09-26·28 실측). SDK 예외 메시지는 뒤에
    // "(Service: …, Status Code: 400, Request ID: …)" 를 덧붙이므로 부분 일치(find)로 본다.
    private static final Pattern PROMPT_TOO_LONG =
            Pattern.compile("prompt is too long: (\\d+) tokens > (\\d+) maximum");

    // 재시도 대기는 지수 증가(200ms → 400ms). 횟수·첫 대기는 설정, 배수는 고정.
    private static final double BACKOFF_MULTIPLIER = 2;

    private final BedrockRuntimeClient bedrockClient;
    private final RetryTemplate retryTemplate;

    // 공유 BedrockRuntimeClient 는 max-attempts=1(생성 호출의 값비싼 자동 재시도 방지)이라 SDK 가 아닌
    // 여기서 CountTokens 만 재시도한다(DEV-552) — 멱등·저비용이라 부작용이 없다. maxRetries 는 최초 시도를 제외한 횟수.
    public BedrockConverseTokenCounter(BedrockRuntimeClient bedrockClient, int maxRetries, Duration retryDelay) {
        this.bedrockClient = bedrockClient;
        this.retryTemplate = new RetryTemplate(RetryPolicy.builder()
                .maxRetries(maxRetries)
                .delay(retryDelay)
                .multiplier(BACKOFF_MULTIPLIER)
                .predicate(BedrockConverseTokenCounter::isRetryable)
                .build());
        this.retryTemplate.setRetryListener(new RetryListener() {
            @Override
            public void beforeRetry(RetryPolicy retryPolicy, Retryable<?> retryable, RetryState retryState) {
                // 재시도로 살아난 건은 Sentry 에 가지 않으므로 일시 오류 빈도는 이 로그로 본다
                log.warn("CountTokens 재시도 [model={}, attempt={}/{}]: {}", retryable.getName(),
                        retryState.getRetryCount() + 1, maxRetries + 1, retryState.getLastException().getMessage());
            }
        });
    }

    @Override
    public TokenCountResult count(String modelId, ConverseTokensRequest input) {
        if (modelId == null || modelId.isBlank()) {
            throw new IllegalArgumentException("modelId는 비어 있을 수 없습니다.");
        }
        if (input == null) {
            throw new IllegalArgumentException("input은 null일 수 없습니다.");
        }
        // CountTokens는 document·image 블록을 받지 못한다("Document input not supported for token
        // counting" — us-east-1 실측, 2026-08-26). 문서는 텍스트로 펼쳐 전달하고(실제 토크나이저 기준
        // 계산), 이미지·PDF 페이지는 로컬 추정(패치식·티어 상한)으로 합산하는 하이브리드로 동작한다.
        long imageTokens = 0;
        List<Message> flattenedMessages = new ArrayList<>();
        for (Message message : input.messages()) {
            List<ContentBlock> blocks = new ArrayList<>();
            for (ContentBlock block : message.content()) {
                switch (block.type()) {
                    case DOCUMENT -> imageTokens += flattenDocument(modelId, block.document(), blocks);
                    case IMAGE -> imageTokens += ConverseMediaSupport.imagePixelTokens(modelId, block.image());
                    // 그 외 블록은 그대로 전달 — 지원 여부 판정은 CountTokens에 맡긴다(거부 시 예외 매핑).
                    default -> blocks.add(block);
                }
            }
            flattenedMessages.add(message.toBuilder().content(blocks).build());
        }
        ConverseTokensRequest flattened = input.toBuilder().messages(flattenedMessages).build();

        String foundationModelId = toFoundationModelId(modelId);
        CountTokensRequest request = CountTokensRequest.builder()
                .modelId(foundationModelId)
                .input(CountTokensInput.fromConverse(flattened))
                .build();
        CountTokensResponse response;
        try {
            // 재시도는 CountTokens 호출만 감싼다 — 문서 펼치기·이미지 토큰 계산은 다시 하지 않는다.
            response = retryTemplate.execute(new Retryable<>() {
                @Override
                public CountTokensResponse execute() {
                    return bedrockClient.countTokens(request);
                }

                @Override
                public String getName() {
                    return foundationModelId; // 재시도 로그의 model 표기
                }
            });
        } catch (RetryException e) {
            throw toTokenCountException(foundationModelId, imageTokens, e.getLastException(), e.getRetryCount() + 1);
        }
        Integer inputTokens = response.inputTokens();
        if (inputTokens == null || inputTokens < 0) {
            throw new TokenCountException(TokenCountException.FailureType.PROVIDER_FAILURE,
                    "Bedrock 토큰 계산 응답이 비정상입니다. (inputTokens: " + inputTokens + ")");
        }
        return toResult(inputTokens, imageTokens);
    }

    // 재시도를 다 쓴(또는 대상이 아니어서 바로 끝난) 마지막 예외를 실패 유형으로 매핑한다. attempts 는 총 시도 횟수.
    private TokenCountException toTokenCountException(String foundationModelId, long imageTokens,
                                                      Throwable cause, int attempts) {
        if (cause instanceof ValidationException || cause instanceof ResourceNotFoundException) {
            Matcher tooLong = cause.getMessage() == null ? null : PROMPT_TOO_LONG.matcher(cause.getMessage());
            if (tooLong != null && tooLong.find()) {
                // 모델 컨텍스트 한도 초과 거절 — 계산조차 안 되는 입력은 모델에도 못 넣으므로 상한 초과로 구분한다(DEV-552).
                // 거절 응답의 토큰 수는 텍스트로 펼친 요청분이라, 정상 경로 totalTokens 와 같은 뜻이 되도록 이미지 토큰을 더한다.
                log.warn("CountTokens 입력 초과 거절 [model={}]: {}", foundationModelId, cause.getMessage());
                long total = Long.parseLong(tooLong.group(1)) + imageTokens;
                if (total > Integer.MAX_VALUE) {
                    return new TokenCountException(TokenCountException.FailureType.UNSUPPORTED_MODEL_OR_INPUT,
                            "합산 토큰 수가 int 범위를 초과했습니다: " + total, cause);
                }
                return TokenCountException.inputTooLong(
                        "문서가 토큰 계산 한도를 초과했습니다. (model: " + foundationModelId + ")", (int) total, cause);
            }
            log.warn("CountTokens 미지원 모델·입력 [model={}]: {}", foundationModelId, cause.getMessage());
            return new TokenCountException(TokenCountException.FailureType.UNSUPPORTED_MODEL_OR_INPUT,
                    "토큰 계산을 지원하지 않는 모델이거나 잘못된 입력입니다. (model: " + foundationModelId + ")", cause);
        }
        if (cause instanceof AwsServiceException || cause instanceof SdkClientException) {
            log.warn("CountTokens 호출 실패 [model={}, attempts={}]: {}", foundationModelId, attempts, cause.getMessage());
            return new TokenCountException(TokenCountException.FailureType.PROVIDER_FAILURE,
                    "Bedrock 토큰 계산 호출에 실패했습니다. (" + attempts + "회 시도)", cause);
        }
        if (cause instanceof RuntimeException runtime) {
            throw runtime;
        }
        if (cause instanceof Error error) {
            throw error;
        }
        throw new IllegalStateException("CountTokens 호출에서 예상하지 못한 예외", cause);
    }

    // 재시도 대상: 5xx·스로틀링·네트워크 오류(DEV-552). 타임아웃은 원인 체인까지 보고 전부 제외한다 —
    // 소켓 read 3분·풀 대기 2분을 세 번 반복하면 HTTP 스레드를 최대 9분 점유하고, 입력이 큰 경우 재시도해도 같다.
    // 400(입력 거부)·403·404 는 결정적 실패라 지연만 늘린다.
    private static boolean isRetryable(Throwable e) {
        if (isTimeout(e)) {
            return false;
        }
        if (e instanceof AwsServiceException aws) {
            return aws.statusCode() >= 500 || aws.isThrottlingException();
        }
        return e instanceof SdkClientException;
    }

    // API 호출 타임아웃 2종은 SdkClientException 자체이고, 소켓 read·연결·풀 대기 타임아웃은
    // InterruptedIOException(SocketTimeout·ConnectTimeout·ConnectionPoolTimeout)이 원인으로 감싸여 온다.
    private static boolean isTimeout(Throwable e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t instanceof ApiCallTimeoutException || t instanceof ApiCallAttemptTimeoutException
                    || t instanceof InterruptedIOException) {
                return true;
            }
        }
        return false;
    }

    // 문서를 이름 → 본문 순의 텍스트 블록으로 펼치고, PDF는 페이지 이미지 토큰
    // 추정치(페이지 수 × 모델 티어 상한)를 반환한다(로컬 합산분).
    private static long flattenDocument(String modelId, DocumentBlock document, List<ContentBlock> blocks) {
        if (document.name() != null) {
            blocks.add(ContentBlock.fromText(document.name()));
        }
        blocks.add(ContentBlock.fromText(ConverseMediaSupport.documentBodyText(document)));
        return ConverseMediaSupport.documentPageImageTokens(modelId, document);
    }

    // 호출자가 텍스트+이미지 합계를 int로 노출하므로 합 기준으로 overflow를 검사한다.
    private TokenCountResult toResult(long textTokens, long imageTokens) {
        if (textTokens + imageTokens > Integer.MAX_VALUE) {
            throw new TokenCountException(TokenCountException.FailureType.UNSUPPORTED_MODEL_OR_INPUT,
                    "합산 토큰 수가 int 범위를 초과했습니다: " + (textTokens + imageTokens));
        }
        return new TokenCountResult((int) textTokens, (int) imageTokens);
    }

    private static String toFoundationModelId(String modelId) {
        int firstDot = modelId.indexOf('.');
        if (firstDot > 0 && CROSS_REGION_PREFIXES.contains(modelId.substring(0, firstDot))) {
            return modelId.substring(firstDot + 1);
        }
        return modelId;
    }
}
