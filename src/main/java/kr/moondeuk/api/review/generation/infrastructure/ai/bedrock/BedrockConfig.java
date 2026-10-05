package kr.moondeuk.api.review.generation.infrastructure.ai.bedrock;

import kr.moondeuk.api.review.generation.infrastructure.S3.PrivateS3ContentReader;
import kr.moondeuk.api.review.generation.infrastructure.S3.S3ContentReader;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import software.amazon.awssdk.auth.credentials.DefaultCredentialsProvider;
import software.amazon.awssdk.awscore.retry.AwsRetryStrategy;
import software.amazon.awssdk.http.apache.ApacheHttpClient;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.bedrockruntime.BedrockRuntimeClient;
import software.amazon.awssdk.services.bedrockruntime.BedrockRuntimeClientBuilder;
import software.amazon.awssdk.services.s3.S3Client;

import java.net.URI;
import java.time.Duration;

@Configuration
public class BedrockConfig {

    @Bean
    public BedrockRuntimeClient bedrockRuntimeClient(
            @Value("${app.ai.bedrock.aws.region}") String region,
            @Value("${app.ai.bedrock.sdk.endpoint:}") String endpoint,
            @Value("${app.ai.bedrock.sdk.read-timeout}") Duration readTimeout,
            @Value("${app.ai.bedrock.sdk.max-attempts}") int maxAttempts,
            @Value("${app.ai.bedrock.sdk.max-connections:64}") int maxConnections,
            @Value("${app.ai.bedrock.sdk.connection-acquisition-timeout:PT2M}") Duration acquisitionTimeout) {
        // 퀴즈 생성(문서 첨부 + 구조화 출력)은 60초를 넘길 수 있다. SDK 기본값(단일 시도 60초 +
        // standard 재시도)이면 타임아웃 시 값비싼 호출을 자동 재시도하므로, 타임아웃·재시도 횟수를
        // 프로퍼티로 관리한다(max-attempts=1이면 재시도 없음). unary converse는 생성 대기 중 응답
        // 바이트가 흐르지 않으므로 socket read 타임아웃에도 같은 값을 적용한다.
        BedrockRuntimeClientBuilder builder = BedrockRuntimeClient.builder()
                .credentialsProvider(DefaultCredentialsProvider.builder().build())
                .region(Region.of(region))
                .overrideConfiguration(config -> config
                        .apiCallTimeout(readTimeout)
                        .apiCallAttemptTimeout(readTimeout)
                        .retryStrategy(AwsRetryStrategy.standardRetryStrategy().toBuilder()
                                .maxAttempts(maxAttempts)
                                .build()))
                // 연결 풀: 워크벤치 팬아웃(DEV-442)이 여러 호출을 동시에 내므로 SDK 기본(50, 10초 대기)보다 넉넉히.
                // 풀이 차면 실패 대신 기다린다 — 동시성 상한은 BedrockConcurrencyLimiter가 별도로 건다
                .httpClientBuilder(ApacheHttpClient.builder()
                        .socketTimeout(readTimeout)
                        .connectionTimeout(Duration.ofSeconds(10))
                        .maxConnections(maxConnections)
                        .connectionAcquisitionTimeout(acquisitionTimeout));
        // 부하테스트 환경(envs/loadtest)만 WireMock 목 주소를 넣는다. 비우면 SDK 기본(bedrock-runtime.<region>).
        // 서명은 태스크 롤 자격증명으로 그대로 붙고 목은 검사하지 않는다 — 태스크 롤에 Bedrock 권한이 없어도 된다
        if (!endpoint.isBlank()) {
            builder.endpointOverride(URI.create(endpoint));
        }
        return builder.build();
    }

    // S3Client 빈은 content의 S3Config가 소유한다. reader는 그 빈을 타입 주입으로 재사용한다.
    @Bean
    public S3ContentReader s3ContentReader(S3Client s3Client) {
        return new PrivateS3ContentReader(s3Client);
    }
}
