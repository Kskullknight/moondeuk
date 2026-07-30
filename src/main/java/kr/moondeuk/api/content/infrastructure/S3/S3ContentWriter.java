package kr.moondeuk.api.content.infrastructure.S3;

public interface S3ContentWriter {

    // 업로드 후 S3ContentReader.download가 이해하는 객체 URL을 반환한다
    String upload(String key, String content, String contentType);

    // 바이너리(노션 이미지 등) 업로드 오버로드
    String upload(String key, byte[] content, String contentType);

    // 고아 객체 정리용 — 없는 키를 지워도 S3에선 성공이므로 best-effort 정리에 안전하다
    void delete(String key);
}
