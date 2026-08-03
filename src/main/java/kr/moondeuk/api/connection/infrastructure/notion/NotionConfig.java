package kr.moondeuk.api.connection.infrastructure.notion;

import kr.moondeuk.api.connection.domain.NotionOauthStateCodec;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.client.RestClient;

@Configuration
@EnableConfigurationProperties(NotionProperties.class)
public class NotionConfig {

    @Bean
    public NotionOauthStateCodec notionOauthStateCodec(NotionProperties properties) {
        return new NotionOauthStateCodec(properties.stateSecret());
    }

    @Bean
    public RestClient notionRestClient(NotionProperties properties) {
        return RestClient.builder()
                .baseUrl(properties.baseUrl())
                .defaultHeader("Notion-Version", properties.apiVersion())
                .build();
    }
}
