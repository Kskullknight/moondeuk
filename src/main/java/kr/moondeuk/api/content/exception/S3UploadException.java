package kr.moondeuk.api.content.exception;

public class S3UploadException extends RuntimeException {
    public S3UploadException(String key, Throwable cause) {
        super("S3에 콘텐츠를 업로드하는 데 실패했습니다. key=" + key, cause);
    }
}
