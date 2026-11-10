package kr.moondeuk.api.content.infrastructure.S3;

import java.net.URI;
import kr.moondeuk.api.content.exception.S3UploadException;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.S3Uri;
import software.amazon.awssdk.services.s3.model.CopyObjectRequest;
import software.amazon.awssdk.services.s3.model.GetUrlRequest;

// CopyObject — 바이트를 앱으로 내려받지 않고 S3 안에서 복사한다(5GB 이하 단일 요청).
public class PrivateS3ObjectCopier implements S3ObjectCopier {

    private final S3Client s3Client;
    private final String bucket;

    public PrivateS3ObjectCopier(S3Client s3Client, String bucket) {
        this.s3Client = s3Client;
        this.bucket = bucket;
    }

    @Override
    public String copy(String sourceUrl, String targetKey) {
        try {
            S3Uri source = s3Client.utilities().parseUri(URI.create(sourceUrl));
            String sourceBucket = source.bucket().orElse(bucket);
            String sourceKey = source.key()
                    .orElseThrow(() -> new IllegalArgumentException("키를 찾을 수 없는 URL: " + sourceUrl));
            s3Client.copyObject(CopyObjectRequest.builder()
                    .sourceBucket(sourceBucket)
                    .sourceKey(sourceKey)
                    .destinationBucket(bucket)
                    .destinationKey(targetKey)
                    .build());
            return s3Client.utilities()
                    .getUrl(GetUrlRequest.builder().bucket(bucket).key(targetKey).build())
                    .toString();
        } catch (Exception e) {
            throw new S3UploadException(targetKey, e);
        }
    }
}
