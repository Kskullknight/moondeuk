package kr.moondeuk.api.shared.config;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 개발자용 API(/api/dev/**)와 개발자 콘솔(/dev)의 단일 게이트.
 * app.dev-api.enabled=true일 때만 붙은 클래스가 빈으로 등록된다(운영 기본 false → 404).
 * 프로퍼티 키는 여기 한 곳에만 둔다. {@code @RestController @DevApi} / {@code @Configuration @DevApi}처럼 나란히 쓴다.
 */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@Documented
@ConditionalOnProperty(name = "app.dev-api.enabled", havingValue = "true")
public @interface DevApi {
}
