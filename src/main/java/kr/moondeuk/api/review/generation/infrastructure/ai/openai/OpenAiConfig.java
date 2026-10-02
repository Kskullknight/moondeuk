package kr.moondeuk.api.review.generation.infrastructure.ai.openai;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

@Configuration
@EnableConfigurationProperties(OpenAiProperties.class)
public class OpenAiConfig {

    // notionRestClient 등 다른 RestClient 빈이 있어 이름으로 주입한다(@Qualifier("openAiRestClient")).
    // 인증 헤더는 호출마다 붙인다 — 키 미설정 검사를 호출 시점에 하기 위해.
    @Bean
    public RestClient openAiRestClient(OpenAiProperties properties) {
        JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory();
        requestFactory.setReadTimeout(properties.readTimeout());
        return RestClient.builder()
                .baseUrl(properties.baseUrl())
                .requestFactory(requestFactory)
                .build();
    }
}
