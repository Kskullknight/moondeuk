package kr.moondeuk.api.review.generation.infrastructure.S3;

import kr.moondeuk.api.content.domain.Content;
import kr.moondeuk.api.content.exception.S3DownloadException;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.S3Uri;
import software.amazon.awssdk.services.s3.S3Utilities;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;

import java.net.URI;

public class PrivateS3ContentReader implements S3ContentReader {
    private final S3Client s3Client;

    public PrivateS3ContentReader(S3Client s3Client) {
        this.s3Client = s3Client;
    }

    @Override
    public byte[] download(String url) {
        S3Utilities utilities = s3Client.utilities();
        S3Uri s3Uri = utilities.parseUri(URI.create(url));

        String bucket = s3Uri.bucket()
                .orElseThrow(() -> new S3DownloadException(
                        new IllegalArgumentException("버킷을 찾을 수 없는 URL: " + url)
                ));

        String key = s3Uri.key()
                .orElseThrow(() -> new S3DownloadException(
                        new IllegalArgumentException("키를 찾을 수 없는 URL: " + url)
                ));

        try {
            return s3Client.getObjectAsBytes(
                    GetObjectRequest.builder()
                            .bucket(bucket)
                            .key(key)
                            .build()
            ).asByteArray();
        } catch (Exception e) {
            throw new S3DownloadException(e);
        }
    }
}
