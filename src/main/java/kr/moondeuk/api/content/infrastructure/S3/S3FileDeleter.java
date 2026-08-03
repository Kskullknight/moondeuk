package kr.moondeuk.api.content.infrastructure.S3;

import lombok.extern.slf4j.Slf4j;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.DeleteObjectRequest;

import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;

/**
 * 회원 탈퇴 하드 삭제 배치에서 S3 객체를 best-effort로 삭제한다.
 * 실패 시 로그만 남기고 진행 — DB 레코드 삭제를 막지 않는다.
 */
@Slf4j
public class S3FileDeleter {

    private final S3Client s3Client;
    private final String bucket;

    public S3FileDeleter(S3Client s3Client, String bucket) {
        this.s3Client = s3Client;
        this.bucket = bucket;
    }

    public void deleteQuietly(String url) {
        try {
            String key = URLDecoder.decode(
                    URI.create(url).getPath().substring(1), StandardCharsets.UTF_8);
            s3Client.deleteObject(DeleteObjectRequest.builder()
                    .bucket(bucket)
                    .key(key)
                    .build());
        } catch (Exception e) {
            log.warn("S3 객체 삭제 실패 (계속 진행): url={}", url, e);
        }
    }
}
