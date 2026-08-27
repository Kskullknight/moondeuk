package kr.moondeuk.api.review.generation.infrastructure.ai.token;

import com.knuddels.jtokkit.Encodings;
import com.knuddels.jtokkit.api.Encoding;
import com.knuddels.jtokkit.api.EncodingType;
import kr.moondeuk.api.review.generation.exception.TokenCountException;
import software.amazon.awssdk.core.document.Document;
import software.amazon.awssdk.services.bedrockruntime.model.ContentBlock;
import software.amazon.awssdk.services.bedrockruntime.model.ConverseTokensRequest;
import software.amazon.awssdk.services.bedrockruntime.model.DocumentBlock;
import software.amazon.awssdk.services.bedrockruntime.model.Message;
import software.amazon.awssdk.services.bedrockruntime.model.SystemContentBlock;

import java.util.Map;

// JTokkit(cl100k_base) 기반 로컬 근사 adapter — Claude/Nova 토크나이저의 정확값이 아닌 예산 판단용 근사치다.
// 특수 토큰 문자열이 섞인 입력도 평문으로 취급해야 하므로 countTokensOrdinary만 사용한다.
// 모든 SDK union은 type() 기준으로 전수 분기하며, 지원하지 않는 variant는 과소계산 대신 명시적으로 실패한다.
// tool 관련 입력(toolConfig, toolUse/toolResult 블록)은 이 프로젝트에서 쓰지 않아 계산하지 않고 거부한다.
// 문서·이미지 환산 규칙은 ConverseMediaSupport로 Bedrock adapter와 공유한다.
public class JtokkitConverseTokenCounter implements ConverseTokenCounter {

    private static final Encoding CL100K = Encodings.newDefaultEncodingRegistry()
            .getEncoding(EncodingType.CL100K_BASE);

    @Override
    public TokenCountResult count(String modelId, ConverseTokensRequest input) {
        if (modelId == null || modelId.isBlank()) {
            throw new IllegalArgumentException("modelId는 비어 있을 수 없습니다.");
        }
        if (input == null) {
            throw new IllegalArgumentException("input은 null일 수 없습니다.");
        }
        if (input.toolConfig() != null) {
            throw unsupported("toolConfig");
        }
        long textTotal = 0;
        long imageTotal = 0;
        for (SystemContentBlock system : input.system()) {
            textTotal += countSystem(system);
        }
        for (Message message : input.messages()) {
            textTotal += countText(message.roleAsString());
            for (ContentBlock block : message.content()) {
                Split split = countContent(modelId, block);
                textTotal += split.text();
                imageTotal += split.image();
            }
        }
        if (input.additionalModelRequestFields() != null) {
            textTotal += countText(toJson(input.additionalModelRequestFields()));
        }
        return toResult(textTotal, imageTotal);
    }

    // 블록 하나의 기여분 — 텍스트 성분과 이미지 성분을 구분해 집계하기 위한 값.
    private record Split(long text, long image) {
        static Split text(long tokens) {
            return new Split(tokens, 0);
        }

        static Split image(long tokens) {
            return new Split(0, tokens);
        }
    }

    private long countSystem(SystemContentBlock system) {
        return switch (system.type()) {
            case TEXT -> countText(system.text());
            case GUARD_CONTENT, CACHE_POINT, UNKNOWN_TO_SDK_VERSION ->
                    throw unsupported("system 블록: " + system.type());
        };
    }

    private Split countContent(String modelId, ContentBlock block) {
        return switch (block.type()) {
            case TEXT -> Split.text(countText(block.text()));
            case DOCUMENT -> countDocument(modelId, block.document());
            case IMAGE -> Split.image(ConverseMediaSupport.imagePixelTokens(modelId, block.image()));
            case TOOL_USE, TOOL_RESULT,
                 VIDEO, AUDIO, GUARD_CONTENT, CACHE_POINT, REASONING_CONTENT,
                 CITATIONS_CONTENT, SEARCH_RESULT, UNKNOWN_TO_SDK_VERSION ->
                    throw unsupported("content 블록: " + block.type());
        };
    }

    // PDF는 추출 텍스트에 더해 페이지마다 모델 티어 상한의 이미지 토큰을 항상 합산한다(추정치).
    private Split countDocument(String modelId, DocumentBlock document) {
        long text = 0;
        if (document.name() != null) {
            text += countText(document.name());
        }
        if (document.context() != null) {
            text += countText(document.context());
        }
        text += countText(ConverseMediaSupport.documentBodyText(document));
        return new Split(text, ConverseMediaSupport.documentPageImageTokens(modelId, document));
    }

    private long countText(String text) {
        return CL100K.countTokensOrdinary(text);
    }

    // 합산은 long으로 하고 결과 변환 시점에만 int 범위를 검사한다 — 대형 입력의 조용한 overflow 방지.
    // 총합(totalTokens)도 int로 노출되므로 합 기준으로 검사한다.
    private TokenCountResult toResult(long textTotal, long imageTotal) {
        if (textTotal + imageTotal > Integer.MAX_VALUE) {
            throw unsupported("합산 토큰 수가 int 범위를 초과했습니다: " + (textTotal + imageTotal));
        }
        return new TokenCountResult((int) textTotal, (int) imageTotal);
    }

    // 토큰 근사용 컴팩트 JSON 직렬화 — 실제 요청 직렬화와 바이트 단위로 같을 필요는 없고,
    // Document의 내용이 빠짐없이 텍스트로 환산되기만 하면 된다.
    private static String toJson(Document document) {
        StringBuilder builder = new StringBuilder();
        appendJson(document, builder);
        return builder.toString();
    }

    private static void appendJson(Document document, StringBuilder builder) {
        if (document == null || document.isNull()) {
            builder.append("null");
            return;
        }
        if (document.isMap()) {
            builder.append('{');
            boolean first = true;
            for (Map.Entry<String, Document> entry : document.asMap().entrySet()) {
                if (!first) {
                    builder.append(',');
                }
                first = false;
                appendJsonString(entry.getKey(), builder);
                builder.append(':');
                appendJson(entry.getValue(), builder);
            }
            builder.append('}');
        } else if (document.isList()) {
            builder.append('[');
            boolean first = true;
            for (Document element : document.asList()) {
                if (!first) {
                    builder.append(',');
                }
                first = false;
                appendJson(element, builder);
            }
            builder.append(']');
        } else if (document.isString()) {
            appendJsonString(document.asString(), builder);
        } else if (document.isBoolean()) {
            builder.append(document.asBoolean());
        } else if (document.isNumber()) {
            builder.append(document.asNumber().stringValue());
        } else {
            throw unsupportedStatic("알 수 없는 Document 타입: " + document);
        }
    }

    private static void appendJsonString(String value, StringBuilder builder) {
        builder.append('"');
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c == '"' || c == '\\') {
                builder.append('\\');
            }
            builder.append(c);
        }
        builder.append('"');
    }

    private TokenCountException unsupported(String detail) {
        return unsupportedStatic(detail);
    }

    private static TokenCountException unsupportedStatic(String detail) {
        return new TokenCountException(TokenCountException.FailureType.UNSUPPORTED_MODEL_OR_INPUT,
                "로컬 토큰 계산이 지원하지 않는 입력입니다. (" + detail + ")");
    }
}
