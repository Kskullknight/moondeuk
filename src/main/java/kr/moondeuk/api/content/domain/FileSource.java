package kr.moondeuk.api.content.domain;

public enum FileSource {
    NOTION("notion"),
    FILE("file");

    private final String directory;

    FileSource(String directory) {
        this.directory = directory;
    }

    public String directory() {
        return directory;
    }
}