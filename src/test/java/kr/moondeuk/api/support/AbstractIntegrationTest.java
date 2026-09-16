package kr.moondeuk.api.support;

import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.mysql.MySQLContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * DB를 사용하는 통합/슬라이스 테스트의 공통 베이스.
 *
 * <p>운영과 동일한 MySQL 8.4 컨테이너를 <b>전체 테스트 통틀어 1개</b>만 기동(싱글턴 패턴)하고,
 * 실제 Flyway 마이그레이션(V1~) + {@code ddl-auto=validate} 로 스키마를 검증한다.
 * 컨테이너 종료는 Testcontainers 의 Ryuk 가 스위트 종료 시 자동 처리한다.
 *
 * <p>MySQL 전용 설정을 모두 이 클래스의 {@link DynamicPropertySource} 에 모아두어,
 * 이 클래스를 상속하지 않은 테스트는 전역 {@code application.properties} 설정을 그대로 쓴다.
 */
public abstract class AbstractIntegrationTest {

    protected static final MySQLContainer MYSQL =
            new MySQLContainer(DockerImageName.parse("mysql:8.4"))
                    .withUrlParam("useUnicode", "true")
                    .withUrlParam("characterEncoding", "utf8");

    static {
        MYSQL.start();
    }

    @DynamicPropertySource
    static void mysqlProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", MYSQL::getJdbcUrl);
        registry.add("spring.datasource.username", MYSQL::getUsername);
        registry.add("spring.datasource.password", MYSQL::getPassword);
        // 여러 @SpringBootTest 컨텍스트가 캐시되며 각자 커넥션 풀을 유지한다.
        // 단일 컨테이너의 max_connections(기본 151) 고갈을 막기 위해 풀을 작게 제한한다.
        registry.add("spring.datasource.hikari.maximum-pool-size", () -> 2);
        // 운영과 동일하게: Flyway 로 스키마 생성 후 Hibernate 는 검증만
        registry.add("spring.flyway.enabled", () -> true);
        registry.add("spring.jpa.hibernate.ddl-auto", () -> "validate");
    }
}
