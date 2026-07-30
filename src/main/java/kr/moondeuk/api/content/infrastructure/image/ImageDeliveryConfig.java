package kr.moondeuk.api.content.infrastructure.image;

import kr.moondeuk.api.content.domain.ImageDeliveryLimits;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

// 이미지 전달 규격 바인딩. 기준값은 설정으로만 주입한다(record 기본값 금지) —
// 값 검증은 ImageDeliveryLimits 생성자가 하므로 잘못된 주입은 부팅 시점에 실패한다.
@Configuration
public class ImageDeliveryConfig {

    @Bean
    public ImageDeliveryLimits imageDeliveryLimits(
            @Value("${app.content.image.max-dimension}") int maxDimension,
            @Value("${app.content.image.max-bytes}") long maxBytes,
            @Value("${app.content.image.max-count}") int maxCount) {
        return new ImageDeliveryLimits(maxDimension, maxBytes, maxCount);
    }
}
