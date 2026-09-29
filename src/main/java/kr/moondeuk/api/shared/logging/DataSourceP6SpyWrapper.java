package kr.moondeuk.api.shared.logging;

import com.p6spy.engine.spy.P6DataSource;
import javax.sql.DataSource;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * DB 쿼리를 Sentry 트랜잭션의 자식 span 으로 기록하기 위해 DataSource 를 p6spy 로 감싼다.
 * <p>
 * JDBC URL·드라이버는 인프라(tfvars) env 로만 주입되고 이 저장소에 없다. URL 을 {@code jdbc:p6spy:...}
 * 로 바꾸는 대신 이미 만들어진 HikariDataSource 빈을 {@link P6DataSource} 로 감싸면 인프라를 건드리지
 * 않고 계측할 수 있다. sentry-jdbc 가 ServiceLoader 로 등록한 SentryJdbcEventListener 를 p6spy 가
 * 집어 활성 트랜잭션이 있을 때만 db span 을 만든다 — 트랜잭션이 샘플링되지 않으면 span 도 없다.
 * p6spy 자체 SQL 로깅은 {@code spy.properties} 의 modulelist 에서 제외했다(중복 로그·오버헤드 방지).
 * <p>
 * {@code sentry.jdbc.tracing-enabled=true} 일 때만 등록한다(dev·prod 만 켠다). 로컬·테스트는 기본 off
 * 라 프록시 오버헤드 없이 그대로 돈다.
 */
@Component
@ConditionalOnProperty(name = "sentry.jdbc.tracing-enabled", havingValue = "true")
public class DataSourceP6SpyWrapper implements BeanPostProcessor {

    @Override
    public Object postProcessAfterInitialization(Object bean, String beanName) {
        if (bean instanceof DataSource dataSource && !(bean instanceof P6DataSource)) {
            return new P6DataSource(dataSource);
        }
        return bean;
    }
}
