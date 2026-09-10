package kr.moondeuk.api.content.exception;

import kr.moondeuk.api.content.domain.FileType;

// 업로드 원본을 저장 형식으로 바꾸지 못함(DEV-475) — ppt·pptx 슬라이드 렌더링 실패(손상·암호화·형식 불일치·슬라이드 0장).
// 업로드 완료(complete) 시점에 발견되는 사용자 파일 문제라 400으로 "파일 교체"를 안내한다(ExpectedFailure).
// 변환기는 fileName을 모르므로 fileType·reason만 담고, 서비스가 fileName을 붙여 다시 던진다.
public class SourceConversionException extends RuntimeException {

    private final FileType fileType;
    private final String reason;
    private final String fileName;

    public SourceConversionException(FileType fileType, String reason, Throwable cause) {
        this(fileType, reason, null, cause);
    }

    public SourceConversionException(SourceConversionException origin, String fileName) {
        this(origin.fileType, origin.reason, fileName, origin.getCause() != null ? origin.getCause() : origin);
    }

    private SourceConversionException(FileType fileType, String reason, String fileName, Throwable cause) {
        super("파일을 변환할 수 없습니다. fileType=" + fileType + ", reason=" + reason
                + (fileName != null ? ", fileName=" + fileName : ""), cause);
        this.fileType = fileType;
        this.reason = reason;
        this.fileName = fileName;
    }

    public FileType fileType() {
        return fileType;
    }

    public String reason() {
        return reason;
    }

    public String fileName() {
        return fileName;
    }
}
