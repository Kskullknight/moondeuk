package kr.moondeuk.api.review.generation.exception;

// 파일 하나의 LLM 입력 토큰(system 프롬프트+문서+이미지)이 상한(LlmInputTokenPolicy)을 초과함(DEV-447).
// 클라이언트가 안내 문구와 재요청(해당 파일 제외)을 조립할 수 있도록 fileId·초과값·기준값을 노출한다
// (에러 응답의 fileId/actual/limit 프로퍼티로 직렬화). 업로드 바이트 상한(SOURCE_SIZE_EXCEEDED)과 별개 계약.
public class LlmInputTokenLimitExceededException extends RuntimeException {

    private final String fileId;
    private final int actualTokens;
    private final int limitTokens;

    public LlmInputTokenLimitExceededException(String fileId, int actualTokens, int limitTokens) {
        super("문서의 LLM 입력 토큰이 상한을 초과했습니다. fileId=" + fileId
                + ", actual=" + actualTokens + ", limit=" + limitTokens);
        this.fileId = fileId;
        this.actualTokens = actualTokens;
        this.limitTokens = limitTokens;
    }

    public String fileId() {
        return fileId;
    }

    public int actualTokens() {
        return actualTokens;
    }

    public int limitTokens() {
        return limitTokens;
    }
}
