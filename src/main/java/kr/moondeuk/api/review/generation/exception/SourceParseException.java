package kr.moondeuk.api.review.generation.exception;

// 퀴즈 소스 문서(PDF·doc·docx·텍스트)를 읽지 못함 — 손상·암호화·인코딩 오류 등 사용자 파일 문제(DEV-475).
// 퀴즈 생성 요청의 토큰 검사 단계에서 발견되며, provider 장애(TokenCountException 502)와 달리 400으로
// "파일 교체" 안내를 하도록 코드를 분리한다. 클라이언트 안내용으로 fileId·fileName을 노출한다.
public class SourceParseException extends RuntimeException {

    private final String fileId;
    private final String fileName;

    public SourceParseException(String fileId, String fileName, Throwable cause) {
        super("파일을 읽을 수 없습니다. fileId=" + fileId + ", fileName=" + fileName, cause);
        this.fileId = fileId;
        this.fileName = fileName;
    }

    public String fileId() {
        return fileId;
    }

    public String fileName() {
        return fileName;
    }
}
