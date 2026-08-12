package kr.moondeuk.api.review.generation.exception;

// PDF 로드 자체가 실패한 경우 — 손상·PDF 아닌 바이트, 그리고 암호화 문서(빈 비밀번호로 열리는 것 포함 전부 거부).
// 로드 후 처리 실패는 PdfProcessingException으로 구분한다.
public class PdfParseException extends RuntimeException {

    public PdfParseException(String message) {
        super(message);
    }

    public PdfParseException(String message, Throwable cause) {
        super(message, cause);
    }
}
