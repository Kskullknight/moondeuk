package kr.moondeuk.api.content.exception;

// 소스(파일·노션 페이지) 크기가 업로드 한도를 초과함. 클라이언트가 안내 문구를 조립할 수 있도록
// 초과값과 기준값을 필드로 노출한다(에러 응답의 actual/limit 프로퍼티로 직렬화).
public class SourceSizeLimitExceededException extends RuntimeException {

    private final long actualBytes;
    private final long limitBytes;

    public SourceSizeLimitExceededException(long actualBytes, long limitBytes) {
        super("소스 크기가 업로드 한도를 초과했습니다. actual=" + actualBytes + ", limit=" + limitBytes);
        this.actualBytes = actualBytes;
        this.limitBytes = limitBytes;
    }

    public long actualBytes() {
        return actualBytes;
    }

    public long limitBytes() {
        return limitBytes;
    }
}
