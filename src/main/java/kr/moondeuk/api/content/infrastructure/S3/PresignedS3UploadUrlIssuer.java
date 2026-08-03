package kr.moondeuk.api.content.infrastructure.S3;

import kr.moondeuk.api.content.exception.FileNotUploadedException;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.DeleteObjectRequest;
import software.amazon.awssdk.services.s3.model.GetUrlRequest;
import software.amazon.awssdk.services.s3.model.HeadObjectRequest;
import software.amazon.awssdk.services.s3.model.HeadObjectResponse;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import software.amazon.awssdk.services.s3.model.S3Exception;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;
import software.amazon.awssdk.services.s3.presigner.model.PresignedPutObjectRequest;
import software.amazon.awssdk.services.s3.presigner.model.PutObjectPresignRequest;

import java.time.Duration;

public class PresignedS3UploadUrlIssuer implements S3UploadUrlIssuer {

    private final S3Presigner presigner;
    private final S3Client s3Client;
    private final String bucket;

    public PresignedS3UploadUrlIssuer(S3Presigner presigner, S3Client s3Client, String bucket) {
        this.presigner = presigner;
        this.s3Client = s3Client;
        this.bucket = bucket;
    }

    @Override
    public String presignPut(String key, String contentType, long contentLength, Duration expiry) {
        PutObjectRequest putObjectRequest = PutObjectRequest.builder()
                .bucket(bucket)
                .key(key)
                .contentType(contentType)
                .contentLength(contentLength)
                .build();

        PutObjectPresignRequest presignRequest = PutObjectPresignRequest.builder()
                .signatureDuration(expiry)
                .putObjectRequest(putObjectRequest)
                .build();

        PresignedPutObjectRequest presigned = presigner.presignPutObject(presignRequest);
        return presigned.url().toString();
    }

    @Override
    public void deleteUploaded(String key) {
        s3Client.deleteObject(DeleteObjectRequest.builder().bucket(bucket).key(key).build());
    }

    @Override
    public UploadedObject verifyUploaded(String key) {
        try {
            HeadObjectResponse head = s3Client.headObject(
                    HeadObjectRequest.builder().bucket(bucket).key(key).build());
            String url = s3Client.utilities()
                    .getUrl(GetUrlRequest.builder().bucket(bucket).key(key).build())
                    .toString();
            return new UploadedObject(head.contentLength(), url);
        } catch (S3Exception e) {
            // 미업로드: ListBucket 권한이 있으면 404(NoSuchKey), 없으면 403으로 온다. 둘 다 "아직 없음"으로 처리.
            if (e.statusCode() == 404 || e.statusCode() == 403) {
                throw new FileNotUploadedException(key);
            }
            throw e;
        }
    }
}
