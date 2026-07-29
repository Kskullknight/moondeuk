package kr.moondeuk.api.content.exception;

// 업로드 파일 크기가 한도를 초과함(presign 사전 검증 · complete 실측 재검증 공통).
public class FileSizeLimitExceededException extends SourceSizeLimitExceededException {

    public FileSizeLimitExceededException(long actualBytes, long limitBytes) {
        super("파일 크기가 업로드 한도를 초과했습니다. actual=" + actualBytes + ", limit=" + limitBytes,
                actualBytes, limitBytes);
    }
}
