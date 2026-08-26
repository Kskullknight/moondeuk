package kr.moondeuk.api.review.generation.infrastructure.ai.token;

import kr.moondeuk.api.review.generation.exception.TokenCountException;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.text.PDFTextStripper;
import software.amazon.awssdk.services.bedrockruntime.model.DocumentBlock;
import software.amazon.awssdk.services.bedrockruntime.model.DocumentFormat;
import software.amazon.awssdk.services.bedrockruntime.model.DocumentSource;
import software.amazon.awssdk.services.bedrockruntime.model.ImageBlock;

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

// 문서·이미지 블록을 토큰 계산용 텍스트/픽셀 토큰으로 환산하는 공용 규칙 —
// JTokkit(로컬 토큰화)과 Bedrock(CountTokens가 document·image 블록을 못 받아 펼쳐서 전달) 양쪽이 공유한다.
// 지원하지 않는 입력은 과소계산 대신 명시적으로 실패한다.
final class ConverseMediaSupport {

    private ConverseMediaSupport() {
    }

    // Claude 비주얼 PDF 모드(citations 활성) 가정: 각 페이지가 추출 텍스트에 더해 이미지로도 처리된다.
    // 페이지 렌더 크기는 비전 규격 상한(장변 1568px)에 페이지 비율을 맞춘 값으로 가정한다 —
    // 실측(3쪽 ≈ 7,000토큰)보다 소폭 과대 추정 쪽이라 예산 판단에 안전하다.
    private static final int VISION_MAX_LONG_EDGE_PX = 1568;

    // 문서 본문을 텍스트로 환산한다 (name·context는 호출자가 별도 합산).
    static String documentBodyText(DocumentBlock document) {
        return switch (document.source().type()) {
            case BYTES -> documentBytesText(document.format(), document.source().bytes().asByteArray());
            case TEXT -> document.source().text();
            case S3_LOCATION, CONTENT, UNKNOWN_TO_SDK_VERSION ->
                    throw unsupported("document source: " + document.source().type());
        };
    }

    private static String documentBytesText(DocumentFormat format, byte[] bytes) {
        if (format == null) {
            throw unsupported("document format 미지정");
        }
        return switch (format) {
            case PDF -> extractPdfText(bytes);
            case TXT, MD, HTML, CSV -> decodeUtf8(bytes);
            case DOC, DOCX, XLS, XLSX, UNKNOWN_TO_SDK_VERSION ->
                    throw unsupported("document format: " + format);
        };
    }

    // citations 활성 PDF의 페이지 이미지 토큰 — Claude 비주얼 모드와 동일하게 페이지마다
    // ceil(w×h/750)을 합산한다. citations 비활성(텍스트 추출 모드)·PDF 아님·페이지 없음이면 0.
    static long documentPageImageTokens(DocumentBlock document) {
        if (document.citations() == null || !Boolean.TRUE.equals(document.citations().enabled())) {
            return 0;
        }
        if (document.format() != DocumentFormat.PDF
                || document.source().type() != DocumentSource.Type.BYTES) {
            return 0;
        }
        return pdfPageImageTokens(document.source().bytes().asByteArray());
    }

    private static long pdfPageImageTokens(byte[] bytes) {
        try (PDDocument document = Loader.loadPDF(bytes)) {
            if (document.isEncrypted()) {
                throw invalidMedia("암호화된 PDF는 지원하지 않습니다.", null);
            }
            long total = 0;
            for (PDPage page : document.getPages()) {
                PDRectangle box = page.getMediaBox();
                total += pageImageTokens(box.getWidth(), box.getHeight());
            }
            return total;
        } catch (IOException e) {
            throw invalidMedia("PDF를 해석하지 못했습니다.", e);
        }
    }

    private static long pageImageTokens(float widthPoints, float heightPoints) {
        double longEdge = Math.max(widthPoints, heightPoints);
        double shortEdge = Math.min(widthPoints, heightPoints);
        long scaledShort = Math.round(shortEdge * VISION_MAX_LONG_EDGE_PX / longEdge);
        long area = (long) VISION_MAX_LONG_EDGE_PX * scaledShort;
        return (area + 749) / 750;
    }

    // 이미지 토큰 근사식: ceil(width × height / 750) — 면적 곱은 long으로 계산해 overflow를 막는다.
    static long imagePixelTokens(ImageBlock image) {
        if (image.error() != null) {
            throw unsupported("error가 기록된 이미지");
        }
        return switch (image.source().type()) {
            case BYTES -> pixelTokens(image.source().bytes().asByteArray());
            case S3_LOCATION, UNKNOWN_TO_SDK_VERSION ->
                    throw unsupported("image source: " + image.source().type());
        };
    }

    private static long pixelTokens(byte[] bytes) {
        long[] dimensions = readImageDimensions(bytes);
        long area = dimensions[0] * dimensions[1];
        return (area + 749) / 750;
    }

    private static long[] readImageDimensions(byte[] bytes) {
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
    private static String extractPdfText(byte[] bytes) {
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
    private static String decodeUtf8(byte[] bytes) {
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

    private static TokenCountException unsupported(String detail) {
        return new TokenCountException(TokenCountException.FailureType.UNSUPPORTED_MODEL_OR_INPUT,
                "로컬 토큰 계산이 지원하지 않는 입력입니다. (" + detail + ")");
    }

    private static TokenCountException invalidMedia(String detail, Throwable cause) {
        return new TokenCountException(TokenCountException.FailureType.INVALID_MEDIA,
                "미디어를 해석하지 못했습니다. (" + detail + ")", cause);
    }
}
