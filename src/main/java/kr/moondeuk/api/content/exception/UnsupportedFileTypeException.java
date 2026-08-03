package kr.moondeuk.api.content.exception;

public class UnsupportedFileTypeException extends RuntimeException {

    private final String fileName;

    public UnsupportedFileTypeException(String fileName) {
        super("지원하지 않는 파일 형식입니다: " + fileName);
        this.fileName = fileName;
    }

    public String getFileName() {
        return fileName;
    }
}
