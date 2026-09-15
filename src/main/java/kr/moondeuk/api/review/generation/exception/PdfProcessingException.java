package kr.moondeuk.api.review.generation.exception;

// PDF 로드는 성공했으나 이후 처리(텍스트 추출·이미지 순회·직렬화·저장)가 실패한 경우.
// 로드 자체가 안 되는 손상·비밀번호 보호 PDF는 PdfParseException으로 구분한다.
public class PdfProcessingException extends RuntimeException {

    public PdfProcessingException(String message) {
        super(message);
    }

    public PdfProcessingException(String message, Throwable cause) {
        super(message, cause);
    }
}
