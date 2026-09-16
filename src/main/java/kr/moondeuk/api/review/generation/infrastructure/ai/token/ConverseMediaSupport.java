package kr.moondeuk.api.review.generation.infrastructure.ai.token;

import kr.moondeuk.api.content.domain.FileType;
import kr.moondeuk.api.content.exception.OfficeDocumentParseException;
import kr.moondeuk.api.content.infrastructure.office.OfficeTextExtractor;
import kr.moondeuk.api.review.generation.exception.TokenCountException;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.encryption.InvalidPasswordException;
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

    // 비전 토큰 규격(Anthropic vision 문서): 이미지는 28×28px 패치 하나가 토큰 하나 — ⌈w/28⌉×⌈h/28⌉.
    // 모델 티어마다 장변·토큰 상한이 있고, 넘는 이미지는 두 상한을 모두 만족하는 최대 크기로 비율을
    // 유지해 축소된다. Claude 규격을 모든 modelId에 같은 방식으로 적용한다 — 비-Claude 모델(Nova 등)의
    // 이미지 토큰화는 다르므로 그 경우는 정확하지 않은 추정치다.
    private static final int PATCH_PX = 28;
    private static final OfficeTextExtractor OFFICE_TEXT = new OfficeTextExtractor();

    enum VisionTier {
        STANDARD(1568, 1568),
        HIGH_RESOLUTION(2576, 4784);

        private final int maxEdgePx;
        private final int maxTokens;

        VisionTier(int maxEdgePx, int maxTokens) {
            this.maxEdgePx = maxEdgePx;
            this.maxTokens = maxTokens;
        }

        int maxTokens() {
            return maxTokens;
        }

        // Claude 4.7 이후(Opus 4.7/4.8/5, Sonnet 5, Fable 5, Mythos)는 고해상 티어, 그 외는 표준 티어.
        static VisionTier of(String modelId) {
            String id = modelId.toLowerCase();
            boolean highResolution = id.contains("claude-opus-4-7") || id.contains("claude-opus-4-8")
                    || id.contains("claude-opus-5") || id.contains("claude-sonnet-5")
                    || id.contains("claude-fable-5") || id.contains("claude-mythos");
            return highResolution ? HIGH_RESOLUTION : STANDARD;
        }
    }

    // 문서 본문을 텍스트로 환산한다 (name은 호출자가 별도 합산). 미리보기는 인라인 bytes만 보낸다.
    static String documentBodyText(DocumentBlock document) {
        return switch (document.source().type()) {
            case BYTES -> documentBytesText(document.format(), document.source().bytes().asByteArray());
            case TEXT, S3_LOCATION, CONTENT, UNKNOWN_TO_SDK_VERSION ->
                    throw unsupported("document source: " + document.source().type());
        };
    }

    private static String documentBytesText(DocumentFormat format, byte[] bytes) {
        if (format == null) {
            throw unsupported("document format 미지정");
        }
        // 업로드 가능한 형식(FileType)만 계산한다 — 그 외(HTML·CSV·XLS 등)는 과소계산 대신 명시적으로 거부한다.
        // 오피스 문서는 Bedrock이 서버에서 텍스트로 변환해 모델에 넘기므로, 같은 본문을 우리가 추출해 근사한다(DEV-475).
        return switch (format) {
            case PDF -> extractPdfText(bytes);
            case MD, TXT -> decodeUtf8(bytes);
            case DOCX -> extractOfficeText(FileType.DOCX, bytes);
            case DOC -> extractOfficeText(FileType.DOC, bytes);
            case HTML, CSV, XLS, XLSX, UNKNOWN_TO_SDK_VERSION ->
                    throw unsupported("document format: " + format);
        };
    }

    // PDF 페이지 이미지 토큰 추정 — Bedrock Converse는 옵션과 무관하게 PDF 각 페이지를 추출 텍스트에
    // 더해 이미지로도 처리·과금한다(2026-08-27 Sonnet 4.6 us-east-1 실측: 페이지당 ≈1,568, 문서 블록
    // 옵션 여부와 무관). 서버 측 래스터 크기는 알 수 없으므로(vision-coordinates 문서) 페이지마다
    // 해당 모델 티어의 이미지당 최대 비전 토큰을 보수 상한 추정치로 합산한다. PDF 아님·페이지 없음이면 0.
    static long documentPageImageTokens(String modelId, DocumentBlock document) {
        if (document.format() != DocumentFormat.PDF
                || document.source().type() != DocumentSource.Type.BYTES) {
            return 0;
        }
        return (long) pdfPageCount(document.source().bytes().asByteArray()) * VisionTier.of(modelId).maxTokens();
    }

    private static int pdfPageCount(byte[] bytes) {
        try (PDDocument document = Loader.loadPDF(bytes)) {
            return document.getNumberOfPages();
        } catch (InvalidPasswordException e) {
            throw invalidMedia("비밀번호로 보호된 PDF는 지원하지 않습니다.", e);
        } catch (IOException e) {
            throw invalidMedia("PDF를 해석하지 못했습니다.", e);
        }
    }

    // 이미지 토큰 추정: 실제 픽셀 치수를 모델 티어 상한에 맞춰 축소한 뒤 ⌈w/28⌉×⌈h/28⌉.
    static long imagePixelTokens(String modelId, ImageBlock image) {
        return switch (image.source().type()) {
            case BYTES -> pixelTokens(VisionTier.of(modelId), image.source().bytes().asByteArray());
            case S3_LOCATION, UNKNOWN_TO_SDK_VERSION ->
                    throw unsupported("image source: " + image.source().type());
        };
    }

    private static long pixelTokens(VisionTier tier, byte[] bytes) {
        int[] dimensions = readImageDimensions(bytes);
        int[] resized = resizedSize(dimensions[0], dimensions[1], tier);
        return patchTokens(resized[0], resized[1]);
    }

    private static long patchTokens(int width, int height) {
        return (long) Math.ceilDiv(width, PATCH_PX) * Math.ceilDiv(height, PATCH_PX);
    }

    // Claude가 이미지를 축소하는 규칙(vision-coordinates 문서의 레퍼런스 구현 이식): 두 상한(장변 px,
    // 비전 토큰)을 모두 만족하는 가장 큰 비율 유지 크기를 장변 기준 이분 탐색으로 찾는다.
    // 단변 반올림은 라이브 API와 같은 half-to-even(Math.rint). 이미 맞으면 그대로 반환.
    private static int[] resizedSize(int width, int height, VisionTier tier) {
        if (fits(width, height, tier)) {
            return new int[]{width, height};
        }
        if (height > width) {
            int[] rotated = resizedSize(height, width, tier);
            return new int[]{rotated[1], rotated[0]};
        }
        double aspectRatio = (double) width / height;
        int lo = 1;      // 항상 맞는 값
        int hi = width;  // 항상 안 맞는 값
        while (lo + 1 < hi) {
            int mid = (lo + hi) / 2;
            if (fits(mid, shortEdge(mid, aspectRatio), tier)) {
                lo = mid;
            } else {
                hi = mid;
            }
        }
        return new int[]{lo, shortEdge(lo, aspectRatio)};
    }

    private static boolean fits(int width, int height, VisionTier tier) {
        return Math.ceilDiv(width, PATCH_PX) * PATCH_PX <= tier.maxEdgePx
                && Math.ceilDiv(height, PATCH_PX) * PATCH_PX <= tier.maxEdgePx
                && patchTokens(width, height) <= tier.maxTokens;
    }

    private static int shortEdge(int longEdge, double aspectRatio) {
        return Math.max((int) Math.rint(longEdge / aspectRatio), 1);
    }

    private static int[] readImageDimensions(byte[] bytes) {
        try (ImageInputStream input = ImageIO.createImageInputStream(new ByteArrayInputStream(bytes))) {
            Iterator<ImageReader> readers = ImageIO.getImageReaders(input);
            if (!readers.hasNext()) {
                throw invalidMedia("이미지 형식을 인식하지 못했습니다.", null);
            }
            ImageReader reader = readers.next();
            try {
                reader.setInput(input);
                return new int[]{reader.getWidth(0), reader.getHeight(0)};
            } finally {
                reader.dispose();
            }
        } catch (IOException e) {
            throw invalidMedia("이미지 치수 판독에 실패했습니다.", e);
        }
    }

    // 입력이 이미 인메모리 byte[]로 도착하는 계약이므로 PDF도 인메모리 로드를 수용한다.
    // 비밀번호 없이 열리지 않는 문서(사용자 비밀번호)만 거부한다 — 소유자 비밀번호만 걸린 문서(isEncrypted()==true지만
    // 빈 비밀번호로 열림)는 뷰어·Bedrock 모두 정상 처리하므로 허용한다(2026-09-10 Converse 실측, PdfParseException 관례와 동일).
    private static String extractPdfText(byte[] bytes) {
        try (PDDocument document = Loader.loadPDF(bytes)) {
            return new PDFTextStripper().getText(document);
        } catch (InvalidPasswordException e) {
            throw invalidMedia("비밀번호로 보호된 PDF는 지원하지 않습니다.", e);
        } catch (IOException e) {
            throw invalidMedia("PDF를 해석하지 못했습니다.", e);
        }
    }

    private static String extractOfficeText(FileType fileType, byte[] bytes) {
        try {
            return OFFICE_TEXT.extract(fileType, bytes);
        } catch (OfficeDocumentParseException e) {
            throw invalidMedia("오피스 문서를 해석하지 못했습니다. (" + fileType + ")", e);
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
