package kr.moondeuk.api.shared.analytics;

import com.posthog.java.PostHog;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
@EnableConfigurationProperties(PostHogProperties.class)
public class PostHogConfig {

    @Bean(destroyMethod = "shutdown")
    @ConditionalOnProperty(prefix = "app.posthog", name = "api-key")
    public PostHog postHog(PostHogProperties properties) {
        return new PostHog.Builder(properties.apiKey()).host(properties.host()).build();
    }
}
