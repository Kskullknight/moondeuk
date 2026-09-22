package kr.moondeuk.api.credit.application;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.List;

@ConfigurationProperties(prefix = "app.admin")
public record AdminProperties(List<String> memberIds) {
    public AdminProperties {
        memberIds = memberIds == null ? List.of() : List.copyOf(memberIds);
    }
}
