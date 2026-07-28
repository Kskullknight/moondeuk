package kr.moondeuk.api.shared.analytics;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

@ConfigurationProperties(prefix = "app.posthog")
public record PostHogProperties(
        String apiKey,
        @DefaultValue("https://us.i.posthog.com") String host,
        @DefaultValue("dev") String environment) {
}
