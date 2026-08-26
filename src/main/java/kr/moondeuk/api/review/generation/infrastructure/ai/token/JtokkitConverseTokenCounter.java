package kr.moondeuk.api.review.generation.infrastructure.ai.token;

import com.knuddels.jtokkit.Encodings;
import com.knuddels.jtokkit.api.Encoding;
import com.knuddels.jtokkit.api.EncodingType;
import kr.moondeuk.api.review.generation.exception.TokenCountException;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;
import software.amazon.awssdk.core.document.Document;
import software.amazon.awssdk.services.bedrockruntime.model.ContentBlock;
import software.amazon.awssdk.services.bedrockruntime.model.ConverseTokensRequest;
import software.amazon.awssdk.services.bedrockruntime.model.DocumentBlock;
import software.amazon.awssdk.services.bedrockruntime.model.DocumentFormat;
import software.amazon.awssdk.services.bedrockruntime.model.ImageBlock;
import software.amazon.awssdk.services.bedrockruntime.model.Message;
import software.amazon.awssdk.services.bedrockruntime.model.SystemContentBlock;

import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.ImageInputStream;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.Iterator;
import java.util.Map;

// JTokkit(cl100k_base) 기반 로컬 근사 adapter — Claude/Nova 토크나이저의 정확값이 아닌 예산 판단용 근사치다.
// 특수 토큰 문자열이 섞인 입력도 평문으로 취급해야 하므로 countTokensOrdinary만 사용한다.
// 모든 SDK union은 type() 기준으로 전수 분기하며, 지원하지 않는 variant는 과소계산 대신 명시적으로 실패한다.
// tool 관련 입력(toolConfig, toolUse/toolResult 블록)은 이 프로젝트에서 쓰지 않아 계산하지 않고 거부한다.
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
        long total = 0;
        for (SystemContentBlock system : input.system()) {
            total += countSystem(system);
        }
        for (Message message : input.messages()) {
            total += countText(message.roleAsString());
            for (ContentBlock block : message.content()) {
                total += countContent(block);
            }
        }
        if (input.additionalModelRequestFields() != null) {
            total += countText(toJson(input.additionalModelRequestFields()));
        }
        return toResult(total);
    }

    private long countSystem(SystemContentBlock system) {
        return switch (system.type()) {
            case TEXT -> countText(system.text());
            case GUARD_CONTENT, CACHE_POINT, UNKNOWN_TO_SDK_VERSION ->
                    throw unsupported("system 블록: " + system.type());
        };
    }

    private long countContent(ContentBlock block) {
        return switch (block.type()) {
            case TEXT -> countText(block.text());
            case DOCUMENT -> countDocument(block.document());
            case IMAGE -> countImage(block.image());
            case TOOL_USE, TOOL_RESULT,
                 VIDEO, AUDIO, GUARD_CONTENT, CACHE_POINT, REASONING_CONTENT,
                 CITATIONS_CONTENT, SEARCH_RESULT, UNKNOWN_TO_SDK_VERSION ->
                    throw unsupported("content 블록: " + block.type());
        };
    }

    private long countDocument(DocumentBlock document) {
        // citations 활성 시 Bedrock이 페이지를 텍스트+이미지로 함께 처리하므로
        // 텍스트 추출만으로는 크게 과소계산한다 — 계산하지 않고 거부한다.
        if (document.citations() != null && Boolean.TRUE.equals(document.citations().enabled())) {
            throw unsupported("citations 활성 문서");
        }
        long total = 0;
        if (document.name() != null) {
            total += countText(document.name());
        }
        if (document.context() != null) {
            total += countText(document.context());
        }
        total += switch (document.source().type()) {
            case BYTES -> countDocumentBytes(document.format(), document.source().bytes().asByteArray());
            case TEXT -> countText(document.source().text());
            case S3_LOCATION, CONTENT, UNKNOWN_TO_SDK_VERSION ->
                    throw unsupported("document source: " + document.source().type());
        };
        return total;
    }

    private long countDocumentBytes(DocumentFormat format, byte[] bytes) {
        if (format == null) {
            throw unsupported("document format 미지정");
        }
        return switch (format) {
            case PDF -> countText(extractPdfText(bytes));
            case TXT, MD, HTML, CSV -> countText(decodeUtf8(bytes));
            case DOC, DOCX, XLS, XLSX, UNKNOWN_TO_SDK_VERSION ->
                    throw unsupported("document format: " + format);
        };
    }

    private long countImage(ImageBlock image) {
        if (image.error() != null) {
            throw unsupported("error가 기록된 이미지");
        }
        return switch (image.source().type()) {
            case BYTES -> imageTokens(image.source().bytes().asByteArray());
            case S3_LOCATION, UNKNOWN_TO_SDK_VERSION ->
                    throw unsupported("image source: " + image.source().type());
        };
    }

    // 이미지 토큰 근사식: ceil(width × height / 750) — 면적 곱은 long으로 계산해 overflow를 막는다.
    private long imageTokens(byte[] bytes) {
        long[] dimensions = readImageDimensions(bytes);
        long area = dimensions[0] * dimensions[1];
        return (area + 749) / 750;
    }

    private long[] readImageDimensions(byte[] bytes) {
        try (ImageInputStream input = ImageIO.createImageInputStream(new ByteArrayInputStream(bytes))) {
            Iterator<ImageReader> readers = ImageIO.getImageReaders(input);
            if (!readers.hasNext()) {
                throw invalidMedia("이미지 형식을 인식하지 못했습니다.", null);
            }
            ImageReader reader = readers.next();
            try {
                reader.setInput(input);
                return new long[]{reader.getWidth(0), reader.getHeight(0)};
            } finally {
                reader.dispose();
            }
        } catch (IOException e) {
            throw invalidMedia("이미지 치수 판독에 실패했습니다.", e);
        }
    }

    // 입력이 이미 인메모리 byte[]로 도착하는 계약이므로 PDF도 인메모리 로드를 수용한다.
    // 암호화 문서는 빈 비밀번호로 열리는 것을 포함해 전부 거부한다(PdfParseException 관례와 동일).
    private String extractPdfText(byte[] bytes) {
        try (PDDocument document = Loader.loadPDF(bytes)) {
            if (document.isEncrypted()) {
                throw invalidMedia("암호화된 PDF는 지원하지 않습니다.", null);
            }
            return new PDFTextStripper().getText(document);
        } catch (IOException e) {
            throw invalidMedia("PDF를 해석하지 못했습니다.", e);
        }
    }

    // 잘못된 바이트를 대체 문자로 조용히 삼키면 토큰 수가 왜곡되므로 strict 디코더를 사용한다.
    private String decodeUtf8(byte[] bytes) {
        try {
            return StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes))
                    .toString();
        } catch (CharacterCodingException e) {
            throw invalidMedia("문서가 올바른 UTF-8이 아닙니다.", e);
        }
    }

    private long countText(String text) {
        return CL100K.countTokensOrdinary(text);
    }

    private TokenCountException invalidMedia(String detail, Throwable cause) {
        return new TokenCountException(TokenCountException.FailureType.INVALID_MEDIA,
                "미디어를 해석하지 못했습니다. (" + detail + ")", cause);
    }

    // 합산은 long으로 하고 결과 변환 시점에만 int 범위를 검사한다 — 대형 입력의 조용한 overflow 방지.
    private TokenCountResult toResult(long total) {
        if (total > Integer.MAX_VALUE) {
            throw unsupported("합산 토큰 수가 int 범위를 초과했습니다: " + total);
        }
        return new TokenCountResult((int) total);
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
