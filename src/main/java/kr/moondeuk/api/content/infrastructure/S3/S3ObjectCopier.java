package kr.moondeuk.api.content.infrastructure.S3;

// 같은 버킷 안 객체 복사(리그 v3 퀴즈 가져가기 — 원본 파일을 가져가는 회원의 member/ 프리픽스로 복사한다).
public interface S3ObjectCopier {

    // sourceUrl(file.url 형식) 객체를 targetKey 로 복사하고 새 객체 URL 을 반환한다
    String copy(String sourceUrl, String targetKey);
}
