package kr.moondeuk.api.review.generation.exception;

// 생성 요청 파일에 LLM 입력 토큰 수가 저장돼 있지 않음(DEV-645) — 토큰은 업로드(complete·노션 가져오기) 때 재어
// 저장되고 생성 요청은 그 값으로만 과금한다. 배포 전에 올라온 파일이 여기 해당하며 재업로드가 필요하다.
// 클라이언트 안내용으로 fileId·fileName을 노출한다.
public class LlmInputTokensMissingException extends RuntimeException {

    private final String fileId;
    private final String fileName;

    public LlmInputTokensMissingException(String fileId, String fileName) {
        super("파일의 LLM 입력 토큰 수가 없습니다. 다시 업로드해야 합니다. fileId=" + fileId + ", fileName=" + fileName);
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
