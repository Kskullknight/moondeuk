package kr.moondeuk.api.review.generation.exception;

// PDF 로드 자체가 실패한 경우 — 손상·PDF 아닌 바이트, 그리고 비밀번호 없이 열리지 않는 문서(사용자 비밀번호).
// 소유자 비밀번호만 걸린 문서는 빈 비밀번호로 열리므로 허용한다(2026-09-10 Bedrock 실측).
// 로드 후 처리 실패는 PdfProcessingException으로 구분한다.
public class PdfParseException extends RuntimeException {

    public PdfParseException(String message) {
        super(message);
    }

    public PdfParseException(String message, Throwable cause) {
        super(message, cause);
    }
}
