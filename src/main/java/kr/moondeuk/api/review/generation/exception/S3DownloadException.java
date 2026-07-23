package kr.moondeuk.api.review.generation.exception;

public class S3DownloadException extends RuntimeException {
    public S3DownloadException(Throwable cause) {
        super("S3에서 콘텐츠를 다운로드하는 데 실패했습니다.", cause);
    }
}
