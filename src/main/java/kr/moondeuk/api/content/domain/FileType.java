package kr.moondeuk.api.content.domain;

import kr.moondeuk.api.content.exception.UnsupportedFileTypeException;

import java.util.Locale;

// 업로드 파일명의 확장자로 판정하는 허용 형식이자 Content에 기록되는 저장 형식.
// TXT·DOC·DOCX는 받은 그대로 저장되어 Bedrock 문서 블록으로 전달된다(DEV-475).
// PPT·PPTX는 업로드 판정에만 쓰이고 저장 시에는 항상 PDF가 된다(슬라이드 렌더링 PDF) — 하위 분기는 PDF와 같은 갈래.
public enum FileType {
    MD("md"),
    PDF("pdf"),
    TXT("txt"),
    DOC("doc"),
    DOCX("docx"),
    PPT("ppt"),
    PPTX("pptx");

    private final String extension;

    FileType(String extension) {
        this.extension = extension;
    }

    public String extension() {
        return extension;
    }

    // 업로드 완료 시 Content에 기록되는 저장 형식 — ppt 계열만 렌더링 PDF로 바뀐다.
    public FileType storedAs() {
        return isSlideDeck() ? PDF : this;
    }

    public boolean isSlideDeck() {
        return this == PPT || this == PPTX;
    }

    // 파일명 끝의 확장자를 확인해 대응하는 FileType으로 변환한다. 지원하지 않으면 예외.
    public static FileType from(String filename) {
        if (filename == null) {
            throw new UnsupportedFileTypeException(filename);
        }

        int dotIndex = filename.lastIndexOf('.');
        if (dotIndex < 0 || dotIndex == filename.length() - 1) {
            throw new UnsupportedFileTypeException(filename);
        }

        String extension = filename.substring(dotIndex + 1).toLowerCase(Locale.ROOT);
        for (FileType type : values()) {
            if (type.extension.equals(extension)) {
                return type;
            }
        }
        throw new UnsupportedFileTypeException(filename);
    }
}