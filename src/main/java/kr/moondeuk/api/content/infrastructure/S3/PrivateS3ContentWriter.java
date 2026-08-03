package kr.moondeuk.api.content.infrastructure.S3;

import kr.moondeuk.api.content.exception.S3UploadException;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.DeleteObjectRequest;
import software.amazon.awssdk.services.s3.model.GetUrlRequest;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;

import java.nio.charset.StandardCharsets;

public class PrivateS3ContentWriter implements S3ContentWriter {

    private final S3Client s3Client;
    private final String bucket;

    public PrivateS3ContentWriter(S3Client s3Client, String bucket) {
        this.s3Client = s3Client;
        this.bucket = bucket;
    }

    @Override
    public String upload(String key, String content, String contentType) {
        return put(key, contentType, RequestBody.fromString(content, StandardCharsets.UTF_8));
    }

    @Override
    public String upload(String key, byte[] content, String contentType) {
        return put(key, contentType, RequestBody.fromBytes(content));
    }

    @Override
    public void delete(String key) {
        s3Client.deleteObject(DeleteObjectRequest.builder().bucket(bucket).key(key).build());
    }

    private String put(String key, String contentType, RequestBody body) {
        try {
            s3Client.putObject(
                    PutObjectRequest.builder()
                            .bucket(bucket)
                            .key(key)
                            .contentType(contentType)
                            .build(),
                    body);
            return s3Client.utilities()
                    .getUrl(GetUrlRequest.builder().bucket(bucket).key(key).build())
                    .toString();
        } catch (Exception e) {
            throw new S3UploadException(key, e);
        }
    }
}
