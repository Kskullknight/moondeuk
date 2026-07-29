package kr.moondeuk.api.content.exception;

// 가져온 노션 페이지 본문(마크다운) 크기가 한도를 초과함.
public class NotionPageSizeLimitExceededException extends SourceSizeLimitExceededException {

    public NotionPageSizeLimitExceededException(long actualBytes, long limitBytes) {
        super("노션 페이지 크기가 업로드 한도를 초과했습니다. actual=" + actualBytes + ", limit=" + limitBytes,
                actualBytes, limitBytes);
    }
}
