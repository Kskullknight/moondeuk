package kr.moondeuk.api.review.generation.infrastructure.ai.token;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import software.amazon.awssdk.services.bedrockruntime.BedrockRuntimeClient;

import java.time.Duration;

// app.ai.token-counter.provider 설정으로 활성 adapter 하나만 등록한다.
// local 선택 시 BedrockRuntimeClient 빈을 조회하지 않는다(애플리케이션 전체의 Bedrock 의존 제거는 아님).
// CountTokens 재시도(DEV-552) 횟수·첫 대기는 설정으로만 주입한다 — 기본값 없이 키 누락은 기동 실패.
@Configuration
public class TokenCounterConfig {

    @Bean
    public ConverseTokenCounter converseTokenCounter(
            @Value("${app.ai.token-counter.provider:bedrock}") String provider,
            @Value("${app.ai.token-counter.retry.max-retries}") int retryMaxRetries,
            @Value("${app.ai.token-counter.retry.delay}") Duration retryDelay,
            ObjectProvider<BedrockRuntimeClient> bedrockClient) {
        return switch (provider) {
            case "bedrock" -> new BedrockConverseTokenCounter(bedrockClient.getObject(), retryMaxRetries, retryDelay);
            case "local" -> new JtokkitConverseTokenCounter();
            default -> throw new IllegalStateException(
                    "알 수 없는 app.ai.token-counter.provider 값입니다: " + provider + " (bedrock|local)");
        };
    }
}
