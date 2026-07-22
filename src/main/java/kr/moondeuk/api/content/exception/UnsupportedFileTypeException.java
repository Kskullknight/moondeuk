package kr.moondeuk.api.content.exception;

public class UnsupportedFileTypeException extends RuntimeException {

    public UnsupportedFileTypeException(String fileName) {
        super("지원하지 않는 파일 형식입니다: " + fileName);
    }
}
