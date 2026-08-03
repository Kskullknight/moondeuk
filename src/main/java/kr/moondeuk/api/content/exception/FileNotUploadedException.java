package kr.moondeuk.api.content.exception;

// 업로드 완료 확정(complete) 시 S3에 해당 객체가 없을 때. 클라이언트가 PUT을 안 했거나 실패한 상황.
public class FileNotUploadedException extends RuntimeException {

    public FileNotUploadedException(String key) {
        super("업로드된 파일을 찾을 수 없습니다: " + key);
    }
}
