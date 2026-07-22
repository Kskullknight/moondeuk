package kr.moondeuk.api.content.infrastructure.S3;

public interface S3ContentWriter {

    // 업로드 후 S3ContentReader.download가 이해하는 객체 URL을 반환한다
    String upload(String key, String content, String contentType);
}
