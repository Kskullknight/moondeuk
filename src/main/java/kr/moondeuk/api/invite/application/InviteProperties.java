package kr.moondeuk.api.invite.application;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "app.invite")
public record InviteProperties(String baseUrl) {

    public String shareUrlOf(String code) {
        return baseUrl + "/" + code;
    }
}
