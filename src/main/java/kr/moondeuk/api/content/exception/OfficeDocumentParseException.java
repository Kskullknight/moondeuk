package kr.moondeuk.api.content.exception;

import kr.moondeuk.api.content.domain.FileType;

// 오피스 문서(doc·docx)를 열거나 텍스트를 읽지 못함 — 손상·암호화·확장자와 다른 실제 형식 등.
// 사용자 입력 문제이므로 호출자가 400 계열로 안내한다(ExpectedFailure).
public class OfficeDocumentParseException extends RuntimeException {

    private final FileType fileType;

    public OfficeDocumentParseException(FileType fileType, Throwable cause) {
        super("오피스 문서를 해석하지 못했습니다. fileType=" + fileType, cause);
        this.fileType = fileType;
    }

    public FileType fileType() {
        return fileType;
    }
}
