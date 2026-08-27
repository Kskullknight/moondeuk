package kr.moondeuk.api.review.generation.infrastructure.ai.token;

import kr.moondeuk.api.review.generation.exception.TokenCountException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import software.amazon.awssdk.awscore.exception.AwsServiceException;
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

import java.util.ArrayList;
import java.util.List;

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

    private final BedrockRuntimeClient bedrockClient;

    public BedrockConverseTokenCounter(BedrockRuntimeClient bedrockClient) {
        this.bedrockClient = bedrockClient;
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
            if (!blocks.isEmpty()) {
                flattenedMessages.add(message.toBuilder().content(blocks).build());
            }
        }
        if (flattenedMessages.isEmpty()) {
            // 이미지 등 로컬 환산 성분만 남은 요청 — CountTokens는 빈 메시지를 받을 수 없다.
            // system 등 계산 못 한 성분이 남아 있으면 과소계산 대신 거부한다.
            if (!input.system().isEmpty() || input.toolConfig() != null
                    || input.additionalModelRequestFields() != null) {
                throw new TokenCountException(TokenCountException.FailureType.UNSUPPORTED_MODEL_OR_INPUT,
                        "텍스트 메시지 없이 system·tool 설정만 있는 요청은 계산할 수 없습니다.");
            }
            return toResult(0, imageTokens);
        }
        ConverseTokensRequest flattened = input.toBuilder().messages(flattenedMessages).build();

        String foundationModelId = toFoundationModelId(modelId);
        CountTokensResponse response;
        try {
            response = bedrockClient.countTokens(CountTokensRequest.builder()
                    .modelId(foundationModelId)
                    .input(CountTokensInput.fromConverse(flattened))
                    .build());
        } catch (ValidationException | ResourceNotFoundException e) {
            log.warn("CountTokens 미지원 모델·입력 [model={}]: {}", foundationModelId, e.getMessage());
            throw new TokenCountException(TokenCountException.FailureType.UNSUPPORTED_MODEL_OR_INPUT,
                    "토큰 계산을 지원하지 않는 모델이거나 잘못된 입력입니다. (model: " + foundationModelId + ")", e);
        } catch (AwsServiceException | SdkClientException e) {
            log.warn("CountTokens 호출 실패 [model={}]: {}", foundationModelId, e.getMessage());
            throw new TokenCountException(TokenCountException.FailureType.PROVIDER_FAILURE,
                    "Bedrock 토큰 계산 호출에 실패했습니다.", e);
        }
        Integer inputTokens = response.inputTokens();
        if (inputTokens == null || inputTokens < 0) {
            throw new TokenCountException(TokenCountException.FailureType.PROVIDER_FAILURE,
                    "Bedrock 토큰 계산 응답이 비정상입니다. (inputTokens: " + inputTokens + ")");
        }
        return toResult(inputTokens, imageTokens);
    }

    // 문서를 이름 → 컨텍스트 → 본문 순의 텍스트 블록으로 펼치고, PDF는 페이지 이미지 토큰
    // 추정치(페이지 수 × 모델 티어 상한)를 반환한다(로컬 합산분).
    private static long flattenDocument(String modelId, DocumentBlock document, List<ContentBlock> blocks) {
        if (document.name() != null) {
            blocks.add(ContentBlock.fromText(document.name()));
        }
        if (document.context() != null) {
            blocks.add(ContentBlock.fromText(document.context()));
        }
        blocks.add(ContentBlock.fromText(ConverseMediaSupport.documentBodyText(document)));
        return ConverseMediaSupport.documentPageImageTokens(modelId, document);
    }

    // 총합(totalTokens)도 int로 노출되므로 합 기준으로 overflow를 검사한다.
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
