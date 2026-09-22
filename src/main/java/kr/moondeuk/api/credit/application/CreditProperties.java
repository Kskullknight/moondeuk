package kr.moondeuk.api.credit.application;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "app.credit")
public record CreditProperties(
        int signupBonus,
        int inviteReward,
        int inviterRewardCap,
        int adminGrantMax
) {
}
