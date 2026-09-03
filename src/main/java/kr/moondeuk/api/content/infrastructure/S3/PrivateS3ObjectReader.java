package kr.moondeuk.api.content.infrastructure.S3;

import kr.moondeuk.api.content.exception.S3ReadException;
import lombok.extern.slf4j.Slf4j;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;

@Slf4j
public class PrivateS3ObjectReader implements S3ObjectReader {

    private final S3Client s3Client;
    private final String bucket;

    public PrivateS3ObjectReader(S3Client s3Client, String bucket) {
        this.s3Client = s3Client;
        this.bucket = bucket;
    }

    @Override
    public byte[] read(String key) {
        try {
            return s3Client.getObjectAsBytes(GetObjectRequest.builder().bucket(bucket).key(key).build()).asByteArray();
        } catch (RuntimeException e) {
            log.error("S3 객체 읽기 실패: key={}", key, e);
            throw new S3ReadException(key, e);
        }
    }
}
