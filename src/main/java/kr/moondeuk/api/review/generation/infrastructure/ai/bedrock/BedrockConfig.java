package kr.moondeuk.api.review.generation.infrastructure.ai.bedrock;

import kr.moondeuk.api.review.generation.infrastructure.S3.PrivateS3ContentReader;
import kr.moondeuk.api.review.generation.infrastructure.S3.S3ContentReader;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import software.amazon.awssdk.auth.credentials.DefaultCredentialsProvider;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.bedrockruntime.BedrockRuntimeClient;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.S3Utilities;

@Configuration
public class BedrockConfig {

    @Bean
    public S3Utilities s3Utilities(@Value("${app.ai.bedrock.aws.region}") String region) {
        return S3Utilities.builder()
                .region(Region.of(region))
                .build();
    }

    @Bean
    public BedrockRuntimeClient bedrockRuntimeClient(@Value("${app.ai.bedrock.aws.region}") String region) {
        return BedrockRuntimeClient.builder()
                .credentialsProvider(DefaultCredentialsProvider.builder().build())
                .region(Region.of(region))
                .build();
    }

    // S3Client 빈은 content의 S3Config가 소유한다. reader는 그 빈을 타입 주입으로 재사용한다.
    @Bean
    public S3ContentReader s3ContentReader(S3Client s3Client) {
        return new PrivateS3ContentReader(s3Client);
    }
}
