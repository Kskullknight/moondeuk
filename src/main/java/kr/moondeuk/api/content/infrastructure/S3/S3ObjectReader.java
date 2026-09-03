package kr.moondeuk.api.content.infrastructure.S3;

// content 도메인이 자기 버킷의 객체를 키로 읽는다 — 업로드 완료 시점의 원본 변환(슬라이드 렌더링, DEV-475)용.
// review의 S3ContentReader(URL 기반 다운로드)와는 별개 관심사·별개 도메인이라 공유하지 않는다.
public interface S3ObjectReader {

    // 지정 키의 객체 바이트를 전부 읽는다. 없거나 실패하면 S3DownloadException 계열 대신 S3UploadException처럼
    // content 도메인 예외(S3ReadException)로 던진다.
    byte[] read(String key);
}
