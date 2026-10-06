package kr.moondeuk.api.review.generation.infrastructure.ai.openai;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

import java.net.http.HttpClient;

@Configuration
@EnableConfigurationProperties(OpenAiProperties.class)
public class OpenAiConfig {

    // notionRestClient 등 다른 RestClient 빈이 있어 이름으로 주입한다(@Qualifier("openAiRestClient")).
    // 인증 헤더는 호출마다 붙인다 — 키 미설정 검사를 호출 시점에 하기 위해.
    @Bean
    public RestClient openAiRestClient(OpenAiProperties properties) {
        // 연결 타임아웃은 JDK HttpClient 쪽 설정(요청 팩토리에는 읽기 타임아웃만 있다) — 없으면 연결 대기가 무한이라
        // BedrockConcurrencyLimiter 퍼밋을 쥔 채 멈춘다(DEV-590)
        HttpClient httpClient = HttpClient.newBuilder().connectTimeout(properties.connectTimeout()).build();
        JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(httpClient);
        requestFactory.setReadTimeout(properties.readTimeout());
        return RestClient.builder()
                .baseUrl(properties.baseUrl())
                .requestFactory(requestFactory)
                .build();
    }
}
