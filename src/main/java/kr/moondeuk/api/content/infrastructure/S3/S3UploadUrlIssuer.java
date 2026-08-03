package kr.moondeuk.api.content.infrastructure.S3;

import java.time.Duration;

// 클라이언트 직접 업로드용 프리사인드 PUT URL 발급 + 업로드 완료 검증(headObject).
// 서버 경유 쓰기(S3ContentWriter, 노션 마크다운)와는 별개 관심사.
public interface S3UploadUrlIssuer {

    // 지정 key로 PUT 가능한 프리사인드 URL을 서명한다. contentType·contentLength가 서명에 바인딩되어
    // 신고한 크기와 다른 바디는 S3가 거부한다.
    String presignPut(String key, String contentType, long contentLength, Duration expiry);

    // key 객체가 실제로 올라왔는지 확인한다. 있으면 실제 size와 정규 객체 URL을 반환, 없으면 예외.
    UploadedObject verifyUploaded(String key);

    // 검증에서 거부된 업로드 객체를 정리한다.
    void deleteUploaded(String key);

    record UploadedObject(long size, String url) {
    }
}
