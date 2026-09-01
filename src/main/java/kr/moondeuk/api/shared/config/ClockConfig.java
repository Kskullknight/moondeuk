package kr.moondeuk.api.shared.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Clock;

// 시간 의존 로직의 테스트 가능성을 위해 Clock을 빈으로 둔다 — 존 변환은 사용처가 책임진다.
@Configuration
public class ClockConfig {

    @Bean
    public Clock clock() {
        return Clock.systemUTC();
    }
}
