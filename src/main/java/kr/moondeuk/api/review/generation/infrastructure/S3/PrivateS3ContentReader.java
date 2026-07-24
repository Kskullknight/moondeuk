package kr.moondeuk.api.review.generation.infrastructure.S3;

import kr.moondeuk.api.review.generation.exception.S3DownloadException;
import lombok.extern.slf4j.Slf4j;
import software.amazon.awssdk.awscore.exception.AwsServiceException;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.S3Uri;
import software.amazon.awssdk.services.s3.S3Utilities;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;

import java.net.URI;

@Slf4j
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
        } catch (AwsServiceException e) {
            // 에러코드(NoSuchKey 등)는 도메인 예외 메시지에 담아 전달하고, AWS 상세 메시지는 로그로만 남긴다.
            String errorCode = e.awsErrorDetails() != null && e.awsErrorDetails().errorCode() != null
                    ? e.awsErrorDetails().errorCode() : "UNKNOWN";
            String awsMessage = e.awsErrorDetails() != null
                    ? e.awsErrorDetails().errorMessage() : e.getMessage();
            log.error("S3 다운로드 실패 [{} / HTTP {}]: {}", errorCode, e.statusCode(), awsMessage, e);
            throw new S3DownloadException(errorCode, e.statusCode(), e);
        } catch (Exception e) {
            log.error("S3 다운로드 실패: {}", url, e);
            throw new S3DownloadException(e);
        }
    }
}
