package kr.moondeuk.api.content.exception;

public class EmptyUploadedFileException extends RuntimeException {

    public EmptyUploadedFileException(String fileName) {
        super("업로드된 파일이 비어 있습니다. fileName=" + fileName);
    }
}
