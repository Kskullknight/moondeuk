package kr.moondeuk.api.shared.config;

import java.net.URI;
import java.time.Duration;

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
// 호출 타임아웃(DEV-705): SDK 기본은 무제한이라 매달린 호출이 하트비트·종료 반납을 막는다. 롱폴링 ReceiveMessage(wait-seconds, 기본 20초)가
// 걸리지 않게 그보다 길게 두고, 가시성 변경은 러너가 요청별로 더 짧게(10초/5초) 건다.
@Configuration
@ConditionalOnProperty(name = "app.queue.transport", havingValue = "sqs")
public class SqsConfig {

    @Bean(destroyMethod = "close")
    public SqsClient sqsClient(@Value("${app.sqs.region}") String region,
                               @Value("${app.sqs.endpoint-override:}") String endpointOverride,
                               @Value("${app.sqs.api-call-timeout:PT30S}") Duration apiCallTimeout,
                               @Value("${app.sqs.api-call-attempt-timeout:PT25S}") Duration apiCallAttemptTimeout) {
        SqsClientBuilder builder = SqsClient.builder()
                .credentialsProvider(DefaultCredentialsProvider.builder().build())
                .region(Region.of(region))
                .overrideConfiguration(config -> config
                        .apiCallTimeout(apiCallTimeout)
                        .apiCallAttemptTimeout(apiCallAttemptTimeout));
        if (endpointOverride != null && !endpointOverride.isBlank()) {
            builder.endpointOverride(URI.create(endpointOverride));
        }
        return builder.build();
    }
}
