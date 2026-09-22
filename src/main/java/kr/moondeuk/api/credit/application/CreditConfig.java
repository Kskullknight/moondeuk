package kr.moondeuk.api.credit.application;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;

@Configuration
@EnableConfigurationProperties({CreditProperties.class, AdminProperties.class})
public class CreditConfig {
}
