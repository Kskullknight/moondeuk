package kr.moondeuk.api.shared.config;

import java.net.URI;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import software.amazon.awssdk.auth.credentials.DefaultCredentialsProvider;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.sqs.SqsClient;
import software.amazon.awssdk.services.sqs.SqsClientBuilder;

// SQS 클라이언트(DEV-694) — S3Config 와 같은 방식(기본 자격증명 체인·리전). 작업 큐가 sqs 일 때만 만든다.
// 엔드포인트 오버라이드는 비어 있지 않을 때만 — 로컬 ElasticMQ·LocalStack 등 에뮬레이터를 붙일 여지(BedrockConfig 선례).
@Configuration
@ConditionalOnProperty(name = "app.queue.transport", havingValue = "sqs")
public class SqsConfig {

    @Bean(destroyMethod = "close")
    public SqsClient sqsClient(@Value("${app.sqs.region}") String region,
                               @Value("${app.sqs.endpoint-override:}") String endpointOverride) {
        SqsClientBuilder builder = SqsClient.builder()
                .credentialsProvider(DefaultCredentialsProvider.builder().build())
                .region(Region.of(region));
        if (endpointOverride != null && !endpointOverride.isBlank()) {
            builder.endpointOverride(URI.create(endpointOverride));
        }
        return builder.build();
    }
}
