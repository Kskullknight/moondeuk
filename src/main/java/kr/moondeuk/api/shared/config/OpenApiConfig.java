package kr.moondeuk.api.shared.config;

import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.security.SecurityRequirement;
import io.swagger.v3.oas.models.security.SecurityScheme;
import io.swagger.v3.oas.models.Components;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

// springdoc 비활성(운영) 시 문서가 생성되지 않아 이 빈은 무해하다 — 전 프로파일에서 동일하게 유지
@Configuration
public class OpenApiConfig {

    private static final String BEARER_SCHEME = "bearerAuth";

    @Bean
    public OpenAPI moondeukOpenApi() {
        return new OpenAPI()
                .info(new Info()
                        .title("문득 API")
                        .version("v1")
                        .description("문득 백엔드 REST API 명세. 대부분의 엔드포인트는 Authorization: Bearer <accessToken> 헤더가 필요하다."))
                // 전역 기본값: JWT 필요. 인증 불필요 엔드포인트는 @SecurityRequirements로 개별 해제한다
                .addSecurityItem(new SecurityRequirement().addList(BEARER_SCHEME))
                .components(new Components().addSecuritySchemes(BEARER_SCHEME,
                        new SecurityScheme()
                                .type(SecurityScheme.Type.HTTP)
                                .scheme("bearer")
                                .bearerFormat("JWT")
                                .description("자체 발급 RS256 액세스 토큰")));
    }
}
