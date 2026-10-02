package kr.moondeuk.api.review.generation.infrastructure.ai;

import kr.moondeuk.api.content.domain.FileType;
import kr.moondeuk.api.content.domain.ImageType;
import kr.moondeuk.api.content.infrastructure.office.OfficeTextExtractor;
import kr.moondeuk.api.review.generation.exception.EmptyQuizSourceException;

import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * 통째 생성(WHOLE_FILE·PDF 슬라이스)의 벤더 공통 준비 규칙 (DEV-596) — Bedrock·OpenAI 가 같은 판정을 쓰도록 한 곳에 둔다.
 * 문서 형식 추론, 빈 문서 판정, 노션 이미지 참조 치환, 첨부 이미지 선택.
 */
public final class QuizSourceSupport {

    private static final OfficeTextExtractor OFFICE_TEXT = new OfficeTextExtractor();

    private QuizSourceSupport() {
    }

    // 확장자로 판정한 문서 형식 — MIME 은 OpenAI input_file 용
    public enum SourceFormat {
        MD("text/markdown"), TXT("text/plain"),
        DOCX("application/vnd.openxmlformats-officedocument.wordprocessingml.document"),
        DOC("application/msword"), PDF("application/pdf");

        private final String mimeType;

        SourceFormat(String mimeType) {
            this.mimeType = mimeType;
        }

        public String mimeType() {
            return mimeType;
        }

        // 텍스트로 그대로 실을 수 있는 형식(마크다운·텍스트) — 바이너리 문서는 첨부한다
        public boolean isText() {
            return this == MD || this == TXT;
        }
    }

    // 확장자로 문서 포맷을 추론한다 (쿼리스트링 무시). 모르면 기존 동작대로 PDF.
    // ppt 계열은 업로드 시 PDF로 저장되므로 여기 오지 않는다.
    public static SourceFormat formatOf(String documentUrl) {
        String path = documentUrl.split("[?#]")[0].toLowerCase();
        if (path.endsWith(".md")) {
            return SourceFormat.MD;
        }
        if (path.endsWith(".txt")) {
            return SourceFormat.TXT;
        }
        if (path.endsWith(".docx")) {
            return SourceFormat.DOCX;
        }
        if (path.endsWith(".doc")) {
            return SourceFormat.DOC;
        }
        return SourceFormat.PDF;
    }

    // 텍스트 포맷(MD·TXT)은 공백뿐인 내용도 빈 문서로 취급하고, 오피스 문서(DOC·DOCX)는 XML 골격 때문에 길이가
    // 항상 있으므로 추출 텍스트로 판정하며, 바이너리(PDF)는 길이만 검사한다.
    // 오피스 문서를 열지 못하면(손상) OfficeDocumentParseException을 그대로 올린다 — 토큰 검사가 먼저 거르는 경로라
    // 여기까지 오는 일은 드물고, 그래도 LLM 에 보내지는 않는다.
    public static void requireNonEmpty(byte[] documentBytes, SourceFormat format) {
        boolean empty = switch (format) {
            case MD, TXT -> new String(documentBytes, StandardCharsets.UTF_8).isBlank();
            case DOCX -> OFFICE_TEXT.extract(FileType.DOCX, documentBytes).isBlank();
            case DOC -> OFFICE_TEXT.extract(FileType.DOC, documentBytes).isBlank();
            case PDF -> documentBytes.length == 0;
        };
        if (empty) {
            throw new EmptyQuizSourceException();
        }
    }

    // 첨부 가능한 것(OTHER 제외)
    public static List<QuizSourceImage> attachable(QuizSourceDocument source) {
        return source.images().stream().filter(image -> image.type().isAttachable()).toList();
    }

    // 모델은 문서 안의 S3 URL을 열어볼 수 없다 — 대응관계를 주지 않으면 도표가 여럿인 노트에서 실제로 틀린다.
    // 전달 시점에만 ![캡션](S3 URL) → ![캡션][이미지 N]으로 치환한다(N = order+1, 첨부 순서와 동일).
    // 미첨부분(OTHER·상한 절단)은 [이미지 N · 미첨부]로 표시한다 — 없는 첨부를 참조해 환각하지 않도록.
    // S3에 저장된 원본 마크다운은 URL 그대로다(앱 렌더링 계약 불변).
    public static byte[] markImageReferences(byte[] documentBytes, List<QuizSourceImage> images,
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

    public static String imageMimeType(ImageType type) {
        return switch (type) {
            case PNG -> "image/png";
            case JPEG -> "image/jpeg";
            case GIF -> "image/gif";
            case WEBP -> "image/webp";
            case OTHER -> throw new IllegalArgumentException("첨부 불가 형식: " + type);
        };
    }
}
