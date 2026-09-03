package kr.moondeuk.api.content.exception;

// 우리 버킷의 객체 읽기 실패(인프라 결함) — 502 STORAGE_FAILED로 나가야 한다(S3UploadException과 같은 부류).
public class S3ReadException extends RuntimeException {
    public S3ReadException(String key, Throwable cause) {
        super("S3에서 콘텐츠를 읽는 데 실패했습니다. key=" + key, cause);
    }
}
