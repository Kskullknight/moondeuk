package kr.moondeuk.api.shared.config;

import kr.moondeuk.api.content.infrastructure.S3.PresignedS3UploadUrlIssuer;
import kr.moondeuk.api.content.infrastructure.S3.PrivateS3ContentWriter;
import kr.moondeuk.api.content.infrastructure.S3.PrivateS3ObjectCopier;
import kr.moondeuk.api.content.infrastructure.S3.PrivateS3ObjectReader;
import kr.moondeuk.api.content.infrastructure.S3.S3ObjectReader;
import kr.moondeuk.api.content.infrastructure.S3.S3ContentWriter;
import kr.moondeuk.api.content.infrastructure.S3.S3ObjectCopier;
import kr.moondeuk.api.content.infrastructure.S3.S3FileDeleter;
import kr.moondeuk.api.content.infrastructure.S3.S3UploadUrlIssuer;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import software.amazon.awssdk.auth.credentials.DefaultCredentialsProvider;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;

// S3 저장 인프라의 소유자는 content 도메인. 공유 S3Client와 writer 빈을 여기서 정의한다.
// review의 reader 빈(BedrockConfig)은 이 S3Client 빈을 타입 주입으로 재사용한다.
@Configuration
public class S3Config {

    @Bean
    public S3Client s3Client(@Value("${app.s3.region}") String region) {
        return S3Client.builder()
                .credentialsProvider(DefaultCredentialsProvider.builder().build())
                .region(Region.of(region))
                .build();
    }

    @Bean
    public S3ContentWriter s3ContentWriter(S3Client s3Client, @Value("${app.s3.bucket}") String bucket) {
        return new PrivateS3ContentWriter(s3Client, bucket);
    }

    // 리그 v3 퀴즈 가져가기 — 원본 파일 복사
    @Bean
    public S3ObjectCopier s3ObjectCopier(S3Client s3Client, @Value("${app.s3.bucket}") String bucket) {
        return new PrivateS3ObjectCopier(s3Client, bucket);
    }

    @Bean
    public S3Presigner s3Presigner(@Value("${app.s3.region}") String region) {
        return S3Presigner.builder()
                .region(Region.of(region))
                .build();
    }

    @Bean
    public S3UploadUrlIssuer s3UploadUrlIssuer(S3Presigner s3Presigner, S3Client s3Client,
                                               @Value("${app.s3.bucket}") String bucket) {
        return new PresignedS3UploadUrlIssuer(s3Presigner, s3Client, bucket);
    }

    // 업로드 완료 시점의 원본 읽기(슬라이드 렌더링, DEV-475) — 키 기반, content 도메인 소유
    @Bean
    public S3ObjectReader s3ObjectReader(S3Client s3Client, @Value("${app.s3.bucket}") String bucket) {
        return new PrivateS3ObjectReader(s3Client, bucket);
    }

    @Bean
    public S3FileDeleter s3FileDeleter(S3Client s3Client, @Value("${app.s3.bucket}") String bucket) {
        return new S3FileDeleter(s3Client, bucket);
    }
}
