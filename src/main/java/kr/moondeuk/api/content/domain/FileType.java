package kr.moondeuk.api.content.domain;

import kr.moondeuk.api.content.exception.UnsupportedFileTypeException;

import java.util.Locale;

public enum FileType {
    MD("md"),
    PDF("pdf");

    private final String extension;

    FileType(String extension) {
        this.extension = extension;
    }

    public String extension() {
        return extension;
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